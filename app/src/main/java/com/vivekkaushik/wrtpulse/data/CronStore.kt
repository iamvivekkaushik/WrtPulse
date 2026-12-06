package com.vivekkaushik.wrtpulse.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.annotation.StringRes
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.Cron
import com.vivekkaushik.wrtpulse.ops.CronAction
import com.vivekkaushik.wrtpulse.ops.CronDraft
import com.vivekkaushik.wrtpulse.ops.CronJob
import com.vivekkaushik.wrtpulse.ops.CronState
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.uiText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How a write ended, as the re-read of the crontab found it. */
data class CronOutcome(val ok: Boolean, val lines: List<UiText>)

/** What Add schedule would write: the new lines and the whole command. */
data class CronPlan(val id: String, val lines: List<String>, val command: String)

/**
 * System › Schedules: root's crontab. Not a uci file, so nothing is staged: Add schedule, a
 * switch and a delete each write at once, after the screen has shown the exact lines and the
 * command. Each write touches only the app's own tagged lines; afterwards the store re-reads
 * the file and goes by what it holds, and by crond running.
 *
 * No dry run: crond has none, and busybox's crontab has no check mode.
 */
class CronStore(
    private val session: RouterSession,
    /** Where writes run: the app's scope, so leaving the page doesn't cut off their re-read. */
    private val scope: CoroutineScope,
    private val settleStepMs: Long = 1_000,
    private val settleTries: Int = 5,
) : Refreshable {

    var state by mutableStateOf<CronState?>(null); private set
    override var loaded by mutableStateOf(false); private set
    override var applying by mutableStateOf(false); private set
    var error by mutableStateOf<UiText?>(null); private set
    var outcome by mutableStateOf<CronOutcome?>(null); private set

    override suspend fun load() {
        read()
    }

    private suspend fun read(): CronState? = try {
        val out = session.exec(Commands.CRON_STATE, timeoutMs = READ_TIMEOUT_MS).requireOk("read crontab")
        Cron.state(out.stdout).also {
            state = it
            loaded = true
            error = null
        }
    } catch (e: SshException) {
        error = e.uiText()
        null
    }

    /** The lines and command [d] would write; null when there's nothing read yet or the draft has a problem. */
    fun plan(d: CronDraft): CronPlan? {
        val s = state ?: return null
        if (Cron.problems(d, s).isNotEmpty()) return null
        return plan(d, s)
    }

    // ---- writing ----

    suspend fun add(d: CronDraft): Boolean {
        val s = state ?: return false
        if (applying) return false
        val problems = Cron.problems(d, s)
        if (problems.isNotEmpty()) return done(false, problems)
        val p = plan(d, s) ?: return done(false, listOf(UiText.res(R.string.cron_not_written_line)))
        val title = if (d.action == CronAction.REBOOT) UiText.res(R.string.cron_title_add_reboot, d.from)
        else UiText.res(R.string.cron_title_add_wifi, d.target.orEmpty(), d.from, d.to)
        return write(p.command, before = s, title = title, diff = p.lines.map { "+ $it" }) { after ->
            val have = after.lines.map { it.trimEnd('\r') }
            val missing = p.lines.filter { it !in have }
            if (missing.isEmpty()) {
                listOf(UiText.plural(R.plurals.cron_done_added, p.lines.size, p.lines.size, p.id, Cron.CRONTAB))
            } else null
        }
    }

    suspend fun setEnabled(job: CronJob, on: Boolean): Boolean {
        if (applying) return false
        val s = state ?: return false
        val ids = job.lines.mapNotNull { it.tag }
        val title = if (on) title(job, R.string.cron_title_on_reboot, R.string.cron_title_on_wifi)
        else title(job, R.string.cron_title_off_reboot, R.string.cron_title_off_wifi)
        return write(Commands.cronSetEnabled(ids, on), before = s, title = title) { after ->
            val now = after.jobs.firstOrNull { it.id == job.id }
            if (now != null && now.enabled == on) {
                listOf(UiText.res(if (on) R.string.cron_done_on else R.string.cron_done_off, Cron.CRONTAB))
            } else null
        }
    }

    suspend fun delete(job: CronJob): Boolean {
        if (applying) return false
        val s = state ?: return false
        val ids = job.lines.mapNotNull { it.tag }
        return write(
            Commands.cronDelete(ids), before = s, title = title(job, R.string.cron_title_delete_reboot, R.string.cron_title_delete_wifi),
            diff = job.lines.map { "- ${it.raw}" },
        ) { after ->
            val left = after.lines.count { Cron.parseLine(it).tag in ids }
            if (left == 0) listOf(UiText.res(R.string.cron_done_deleted, job.id, Cron.CRONTAB)) else null
        }
    }

    fun startAdd(d: CronDraft): Deferred<Boolean> = launch { add(d) }
    fun startSetEnabled(job: CronJob, on: Boolean): Deferred<Boolean> = launch { setEnabled(job, on) }
    fun startDelete(job: CronJob): Deferred<Boolean> = launch { delete(job) }

    private fun launch(block: suspend () -> Boolean): Deferred<Boolean> {
        val result = CompletableDeferred<Boolean>()
        scope.launch { result.complete(block()) }
        return result
    }

    /**
     * Runs [command], then re-reads until [check] says the file holds the change and crond runs.
     * Says whether the other lines came through the write as they were.
     */
    private suspend fun write(
        command: String,
        before: CronState,
        title: UiText,
        diff: List<String> = emptyList(),
        check: (CronState) -> List<UiText>?,
    ): Boolean {
        applying = true
        error = null
        outcome = null
        // Crontab writes are journaled (#25) like uci changes: the lines, the command, the re-read.
        journal = session.journal?.begin(JournalArea.System, UiText.res(R.string.cron_journal_screen), title, diff, listOf(command)).closeOnCancel()
        try {
            val result = try {
                session.exec(command, timeoutMs = WRITE_TIMEOUT_MS)
            } catch (e: SshException) {
                read()
                return done(false, listOf(UiText.res(R.string.cron_write_failed, e.uiText())))
            }
            if (result.exitCode == 3) {
                read()
                val why = said(result)?.let { UiText.res(R.string.cron_not_written_said, it) }
                    ?: UiText.res(R.string.cron_not_written_changed)
                return done(false, listOf(why), exitCode = result.exitCode)
            }
            var last: CronState? = null
            var found: List<UiText>? = null
            for (i in 0 until settleTries) {
                if (i > 0) delay(settleStepMs)
                val now = read() ?: continue
                last = now
                found = check(now)
                if (found != null && now.running) break
            }
            val after = last ?: return done(
                false,
                listOf(UiText.res(R.string.cron_reread_failed, result.exitCode, error ?: UiText.verbatim("null"))),
                exitCode = result.exitCode,
            )
            val lines = mutableListOf<UiText>()
            val ok = found != null
            lines += found ?: listOf(
                when {
                    result.ok -> UiText.res(R.string.cron_no_change)
                    else -> said(result)?.let { UiText.res(R.string.cron_no_change_exit_said, result.exitCode, it) }
                        ?: UiText.res(R.string.cron_no_change_exit, result.exitCode)
                }
            )
            lines += othersLine(before, after)
            lines += UiText.res(
                when {
                    after.running && after.enabled -> R.string.cron_crond_ok
                    after.running -> R.string.cron_crond_not_enabled
                    after.jobLines == 0 -> R.string.cron_crond_idle
                    else -> R.string.cron_crond_down
                }
            )
            return done(ok && (after.running || after.jobLines == 0), lines, exitCode = result.exitCode)
        } finally {
            applying = false
        }
    }

    /** Whether every line the app doesn't own reads back as it was, in the same order. */
    private fun othersLine(before: CronState, after: CronState): UiText {
        val a = before.lines.filter { Cron.parseLine(it).tag == null }.map { it.trimEnd('\r') }.filter { it.isNotBlank() }
        val b = after.lines.filter { Cron.parseLine(it).tag == null }.map { it.trimEnd('\r') }.filter { it.isNotBlank() }
        return if (a == b) {
            UiText.plural(R.plurals.cron_others_unchanged, a.size)
        } else {
            UiText.res(R.string.cron_others_differ)
        }
    }

    /** The journal entry of the write in flight, closed by [done]. */
    private var journal: JournalHandle? = null

    /** The journal's title for a switch or delete of [job]: [reboot] with its time, [wifi] with its section and window. */
    private fun title(job: CronJob, @StringRes reboot: Int, @StringRes wifi: Int): UiText =
        if (job.action == CronAction.REBOOT) UiText.res(reboot, job.at)
        else UiText.res(wifi, job.target.orEmpty(), job.at, job.until.orEmpty())

    /**
     * Ends a write: [lines] for the screen, and the journal entry of the write in flight —
     * kept when [ok], else failed with the router's [exitCode]. A refusal before the write has
     * no entry open, so nothing is journaled for it.
     */
    private fun done(ok: Boolean, lines: List<UiText>, exitCode: Int? = null): Boolean {
        outcome = CronOutcome(ok, lines)
        journal?.let { j ->
            val text = lines.reduceOrNull { a, b -> UiText.res(R.string.common_sentences_2, a, b) } ?: UiText.verbatim("")
            if (ok) j.kept(readBack = text, rollback = UiText.res(R.string.common_rollback_none))
            else j.failed(text, exitCode = exitCode?.takeIf { it != 0 })
        }
        journal = null
        return ok
    }

    private fun said(result: ExecResult): String? =
        result.stderr.ifBlank { result.stdout }.lines().map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" ").takeLast(240).ifEmpty { null }

    companion object {
        const val READ_TIMEOUT_MS = 20_000L
        const val WRITE_TIMEOUT_MS = 30_000L

        /** The lines and command for [d] against [s]; null when a value isn't one the app writes. */
        fun plan(d: CronDraft, s: CronState): CronPlan? = try {
            val id = Cron.nextId(s.lines)
            val lines = Cron.lines(d, id)
            CronPlan(id, lines, Commands.cronAdd(lines))
        } catch (e: IllegalArgumentException) {
            null
        }
    }
}
