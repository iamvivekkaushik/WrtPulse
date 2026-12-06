package com.vivekkaushik.wrtpulse.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.InstallPlan
import com.vivekkaushik.wrtpulse.ops.Parsers
import com.vivekkaushik.wrtpulse.ops.Usage
import com.vivekkaushik.wrtpulse.ops.UsageState
import com.vivekkaushik.wrtpulse.ops.UsageSwitches
import com.vivekkaushik.wrtpulse.text.Outcome
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.uiText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay

/** How an Apply or an install ended, as the re-read after it found the router. */
data class UsageOutcome(val ok: Boolean, val lines: List<UiText>)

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
    var error by mutableStateOf<UiText?>(null); private set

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
        error = e.uiText()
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
        journal = session.journal?.let { j ->
            j.begin(
                JournalArea.Clients, UiText.res(R.string.usage_journal_screen),
                JournalTitles.of(UiText.res(R.string.usage_journal_subject), diff), diff, listOf(command),
            )
        }?.closeOnCancel()
        try {
            val result = try {
                session.exec(command, timeoutMs = WRITE_TIMEOUT_MS)
            } catch (e: SshException) {
                val now = read()
                if (now != null && Usage.holds(now, want)) staged = null
                return finish(false, listOf(UiText.res(R.string.usage_apply_lost, e.uiText())) + now?.let { readBack(it) }.orEmpty())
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
                        listOf(UiText.res(R.string.usage_applied)) + readBack(now) + copyLines(copied, failed, now),
                    )
                }
            }
            val after = last
            if (after != null && Usage.holds(after, want)) staged = null
            return finish(
                false,
                copyNote.orEmpty() + notApplied(after, target, pidBefore, result) +
                    if (copyNote == null) copyLines(copied, failed, after) else emptyList(),
                exitCode = result.exitCode.takeIf { !result.ok },
            )
        } finally {
            applying = false
        }
    }

    /** The journal entry (#25) of the Apply in flight, closed by [finish]. */
    private var journal: JournalHandle? = null

    /** [exitCode] is the command's, when it failed: the journal keeps it beside the words. */
    private fun finish(kept: Boolean, lines: List<UiText>, exitCode: Int? = null): Boolean {
        outcome = UsageOutcome(kept, lines)
        val words = sentences(lines)
        journal?.let {
            if (kept) it.kept(readBack = words, rollback = UiText.res(R.string.common_rollback_none))
            else it.failed(words, exitCode = exitCode)
        }
        journal = null
        afterApply?.invoke(kept)
        return kept
    }

    /** uci's three options, and procd's nlbwmon with its command line. */
    private fun readBack(now: UsageState): List<UiText> {
        val c = now.config
        val uci = UiText.res(R.string.usage_readback_uci, c.effectiveInterval, c.effectiveGenerations, c.effectiveDirectory)
        val proc = if (now.running) {
            val i = now.arg("-I") ?: "?"
            val g = now.arg("-G") ?: "?"
            val o = now.arg("-o") ?: "?"
            now.pid?.let { UiText.res(R.string.usage_readback_runs_pid, it, i, g, o) }
                ?: UiText.res(R.string.usage_readback_runs, i, g, o)
        } else {
            UiText.res(R.string.usage_readback_not_running)
        }
        val n = now.fileCount
        val where = when (now.inRam) {
            true -> UiText.plural(R.plurals.usage_readback_files_ram, n, now.directory, n)
            false -> UiText.plural(R.plurals.usage_readback_files_fs, n, now.directory, now.filesystem.orEmpty(), n)
            null -> UiText.plural(R.plurals.usage_readback_files, n, now.directory, n)
        }
        return listOf(uci, proc, where)
    }

    private fun copyLines(copied: Int, failed: List<String>, now: UsageState?): List<UiText> = buildList {
        if (copied > 0) {
            add(
                now?.directory?.let { UiText.plural(R.plurals.usage_copied, copied, copied, it) }
                    ?: UiText.plural(R.plurals.usage_copied_new_dir, copied, copied),
            )
        }
        if (failed.isNotEmpty()) add(UiText.res(R.string.usage_copy_failed, LanStore.commaList(failed.map { UiText.verbatim(it) })))
    }

    private fun rolledBackLines(failed: List<String>, dir: String): List<UiText> = listOf(
        when {
            failed.any { it.startsWith("/") } -> UiText.res(R.string.usage_mkdir_rolled_back, failed.first { it.startsWith("/") }, dir)
            failed.isEmpty() -> UiText.res(R.string.usage_copy_rolled_back_any, dir)
            else -> UiText.res(R.string.usage_copy_rolled_back, LanStore.commaList(failed.map { UiText.verbatim(it) }), dir)
        },
    )

    /**
     * A failed copy (or a directory that couldn't be made: the script names the directory, a
     * path, instead of a file) whose rollback couldn't set or commit the old directory either.
     */
    private fun rollbackFailedLines(failed: List<String>, dir: String): List<UiText> = listOf(
        when {
            failed.any { it.startsWith("/") } -> UiText.res(R.string.usage_mkdir_rollback_failed, failed.first { it.startsWith("/") }, dir)
            failed.isEmpty() -> UiText.res(R.string.usage_copy_rollback_failed_any, dir)
            else -> UiText.res(R.string.usage_copy_rollback_failed, LanStore.commaList(failed.map { UiText.verbatim(it) }), dir)
        },
    )

    private fun notApplied(after: UsageState?, want: UsageSwitches, pidBefore: Int?, result: ExecResult): List<UiText> {
        val waited = (settleTries * settleStepMs / 1000).toInt()
        val exit = if (result.ok) null else said(result)?.let { UiText.res(R.string.usage_exit_said, result.exitCode, UiText.verbatim(it)) }
            ?: UiText.res(R.string.usage_exit, result.exitCode)
        if (after == null) return listOfNotNull(UiText.res(R.string.usage_reread_failed, error ?: UiText.res(R.string.common_no_answer)), exit)
        val why = when {
            after.uncommitted.isNotEmpty() -> UiText.res(R.string.usage_why_uncommitted, after.uncommitted.size)
            Usage.switches(after) != want -> UiText.res(R.string.usage_why_uci, waited)
            !after.running -> UiText.res(R.string.usage_why_not_running, waited)
            pidBefore != null && after.pid == pidBefore -> UiText.res(R.string.usage_why_same_pid, pidBefore)
            !Usage.runsWith(after) -> UiText.res(R.string.usage_why_args)
            else -> UiText.res(R.string.usage_why_procd)
        }
        return listOf(why) + readBack(after) + listOfNotNull(exit)
    }

    // ---- nlbwmon itself ----

    suspend fun planInstall(): InstallPlan = try {
        val out = session.exec(Commands.NLBW_PLAN, timeoutMs = PLAN_TIMEOUT_MS)
        Parsers.installPlan(Parsers.sections(out.stdout))
    } catch (e: SshException) {
        InstallPlan("opkg", emptyList(), null, UiText.res(R.string.common_failed, e.uiText()))
    }

    /**
     * Runs the install the user approved, then re-reads: nlbw has to be on the router now.
     * Journaled (#25) as an install; the body is [installRun].
     */
    suspend fun install(): Outcome =
        session.journal.action(
            JournalArea.System, UiText.res(R.string.usage_journal_screen), UiText.res(R.string.usage_journal_install),
            listOf(Commands.NLBW_INSTALL),
        ) { installRun() }

    private suspend fun installRun(): Outcome {
        if (applying) return Outcome.notSent(failed(UiText.res(R.string.usage_install_busy)))
        applying = true
        try {
            val result = try {
                session.exec(Commands.NLBW_INSTALL, timeoutMs = INSTALL_TIMEOUT_MS)
            } catch (e: SshException) {
                return Outcome.failed(failed(e.uiText()))
            }
            val after = read() ?: return Outcome.failed(
                failed(UiText.res(R.string.usage_install_reread_failed, error ?: UiText.res(R.string.common_no_answer))),
            )
            if (!after.installed) {
                return Outcome.failed(
                    failed(said(result)?.let { UiText.verbatim(it) } ?: UiText.res(R.string.usage_install_missing, result.exitCode)),
                    exitCode = result.exitCode,
                )
            }
            val at = after.binPath.orEmpty()
            return Outcome.done(
                UiText.res(if (after.running) R.string.usage_installed_running else R.string.usage_installed_idle, at),
            )
        } finally {
            applying = false
        }
    }

    private fun failed(why: UiText) = UiText.res(R.string.common_failed, why)

    private fun said(result: ExecResult): String? =
        result.stderr.ifBlank { result.stdout }.lines().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("wrtpulse-") }
            .joinToString(" ").takeLast(240).ifEmpty { null }

    companion object {
        /** Lines as one paragraph, for the journal. */
        fun sentences(lines: List<UiText>): UiText =
            lines.reduceOrNull { a, b -> UiText.res(R.string.common_sentences_2, a, b) } ?: UiText.verbatim("")

        /** Up to 70 nlbw reads of gzipped files. */
        const val READ_TIMEOUT_MS = 60_000L

        /** The stop waits up to 10 s for nlbwmon to write and exit; the copy and start after. */
        const val WRITE_TIMEOUT_MS = 90_000L
        const val PLAN_TIMEOUT_MS = 90_000L
        const val INSTALL_TIMEOUT_MS = 300_000L
    }
}
