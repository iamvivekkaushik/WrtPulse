package com.vivekkaushik.wrtpulse.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.Cron
import com.vivekkaushik.wrtpulse.ops.CronAction
import com.vivekkaushik.wrtpulse.ops.CronDraft
import com.vivekkaushik.wrtpulse.ops.CronJob
import com.vivekkaushik.wrtpulse.ops.CronState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How a write ended, as the re-read of the crontab found it. */
data class CronOutcome(val ok: Boolean, val lines: List<String>)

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
    var error by mutableStateOf<String?>(null); private set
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
        error = e.message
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
        val p = plan(d, s) ?: return done(false, listOf("Nothing was written: a line isn't one the app writes."))
        val what = if (d.action == CronAction.REBOOT) "Nightly reboot at ${d.from}" else "Wi-Fi ${d.target ?: ""} off ${d.from}–${d.to}"
        return write(p.command, before = s, title = "Add schedule: $what", diff = p.lines.map { "+ $it" }) { after ->
            val have = after.lines.map { it.trimEnd('\r') }
            val missing = p.lines.filter { it !in have }
            if (missing.isEmpty()) {
                listOf("Added: ${p.lines.size} line${if (p.lines.size == 1) "" else "s"} tagged wrtpulse:${p.id}, read back from ${Cron.CRONTAB}.")
            } else null
        }
    }

    suspend fun setEnabled(job: CronJob, on: Boolean): Boolean {
        if (applying) return false
        val s = state ?: return false
        val ids = job.lines.mapNotNull { it.tag }
        return write(Commands.cronSetEnabled(ids, on), before = s, title = "${if (on) "Switch on" else "Switch off"} schedule: ${label(job)}") { after ->
            val now = after.jobs.firstOrNull { it.id == job.id }
            if (now != null && now.enabled == on) {
                listOf("${if (on) "Switched on" else "Switched off"}: read back from ${Cron.CRONTAB}" +
                    if (on) "." else ", where its lines stay, commented out.")
            } else null
        }
    }

    suspend fun delete(job: CronJob): Boolean {
        if (applying) return false
        val s = state ?: return false
        val ids = job.lines.mapNotNull { it.tag }
        return write(
            Commands.cronDelete(ids), before = s, title = "Delete schedule: ${label(job)}",
            diff = job.lines.map { "- ${it.raw}" },
        ) { after ->
            val left = after.lines.count { Cron.parseLine(it).tag in ids }
            if (left == 0) listOf("Deleted: no line tagged wrtpulse:${job.id} is left in ${Cron.CRONTAB}.") else null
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
        title: String,
        diff: List<String> = emptyList(),
        check: (CronState) -> List<String>?,
    ): Boolean {
        applying = true
        error = null
        outcome = null
        // Crontab writes are journaled (#25) like uci changes: the lines, the command, the re-read.
        journal = session.journal?.begin(JournalArea.System, "System › Schedules", title, diff, listOf(command)).closeOnCancel()
        try {
            val result = try {
                session.exec(command, timeoutMs = WRITE_TIMEOUT_MS)
            } catch (e: SshException) {
                read()
                return done(false, listOf("Couldn't write: ${e.message}"))
            }
            if (result.exitCode == 3) {
                read()
                return done(false, listOf("Nothing was written: " + (said(result) ?: "the crontab changed since it was read") + ". Read again and retry."))
            }
            var last: CronState? = null
            var found: List<String>? = null
            for (i in 0 until settleTries) {
                if (i > 0) delay(settleStepMs)
                val now = read() ?: continue
                last = now
                found = check(now)
                if (found != null && now.running) break
            }
            val after = last ?: return done(false, listOf("The command ran (exit ${result.exitCode}), but the crontab couldn't be re-read: $error"))
            val lines = mutableListOf<String>()
            val ok = found != null
            lines += found ?: listOf(
                "The crontab doesn't show the change" + if (result.ok) "." else ": the command exited ${result.exitCode}" +
                    (said(result)?.let { ", $it" } ?: "") + "."
            )
            lines += othersLine(before, after)
            lines += when {
                after.running && after.enabled -> "cron restarted: crond runs and starts at boot."
                after.running -> "crond runs, but cron isn't enabled at boot."
                after.jobLines == 0 -> "crond isn't running; with no jobs in the file, nothing is missed."
                else -> "crond isn't running after the restart."
            }
            return done(ok && (after.running || after.jobLines == 0), lines)
        } finally {
            applying = false
        }
    }

    /** Whether every line the app doesn't own reads back as it was, in the same order. */
    private fun othersLine(before: CronState, after: CronState): String {
        val a = before.lines.filter { Cron.parseLine(it).tag == null }.map { it.trimEnd('\r') }.filter { it.isNotBlank() }
        val b = after.lines.filter { Cron.parseLine(it).tag == null }.map { it.trimEnd('\r') }.filter { it.isNotBlank() }
        return if (a == b) {
            "The other ${a.size} line${if (a.size == 1) "" else "s"} read back unchanged, in order."
        } else {
            "The other lines differ from the last read: something else changed the file in between."
        }
    }

    /** The journal entry of the write in flight, closed by [done]. */
    private var journal: JournalHandle? = null

    private fun label(job: CronJob): String =
        if (job.action == CronAction.REBOOT) "reboot at ${job.at}" else "Wi-Fi ${job.target ?: ""} off ${job.at}–${job.until ?: ""}"

    private fun done(ok: Boolean, lines: List<String>): Boolean {
        outcome = CronOutcome(ok, lines)
        journal?.let { j ->
            val text = lines.joinToString(" ")
            if (ok) j.kept(readBack = text, rollback = "none armed")
            else if (JournalHandle.notSent(text)) j.discard()
            else j.failed(text)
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
