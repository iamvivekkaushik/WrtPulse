package com.vivekkaushik.wrtpulse.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.DiagTarget
import com.vivekkaushik.wrtpulse.ops.Dns
import com.vivekkaushik.wrtpulse.ops.DnsRecord
import com.vivekkaushik.wrtpulse.ops.DnsRecordDraft
import com.vivekkaushik.wrtpulse.ops.DnsRecordRow
import com.vivekkaushik.wrtpulse.ops.DnsRecordType
import com.vivekkaushik.wrtpulse.ops.DnsRecords
import com.vivekkaushik.wrtpulse.ops.DnsRecordsState
import com.vivekkaushik.wrtpulse.ops.TargetCheck
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.uiText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Network › DNS records: LuCI's `domain`, `cname`, `mxhost`, `srvhost`, and `dnsrr` sections
 * in `/etc/config/dhcp`. Every change is staged here, checked before save and before apply,
 * committed as one `uci batch`, and verified by re-reading (and looking up a changed hostname
 * or alias through dnsmasq).
 */
class DnsRecordsStore(
    private val session: RouterSession,
    private val scope: CoroutineScope,
    private val settleStepMs: Long = 1_500,
    private val settleTries: Int = 6,
) : Refreshable {

    var state by mutableStateOf<DnsRecordsState?>(null); private set
    override var loaded by mutableStateOf(false); private set
    override var applying by mutableStateOf(false); private set
    var error by mutableStateOf<UiText?>(null); private set
    var outcome by mutableStateOf<DnsOutcome?>(null); private set

    /** Saved section → staged replacement record. */
    val edits = mutableStateMapOf<String, DnsRecord>()
    /** Full uci paths staged for delete (`dhcp.cfg0c8d27`). */
    val deletions = mutableStateListOf<String>()
    val drafts = mutableStateListOf<DnsRecordDraft>()
    private var nextDraftId by mutableIntStateOf(1)

    /** Auto-snapshot hook; a failure here aborts the apply. */
    var beforeApply: (suspend () -> Unit)? = null
    /** Told how each apply ended. */
    var afterApply: ((kept: Boolean) -> Unit)? = null

    val pendingCount: Int get() = edits.size + deletions.size + drafts.size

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

    private suspend fun read(): DnsRecordsState? = try {
        val out = session.exec(Commands.DNS_RECORDS_STATE, timeoutMs = DnsStore.READ_TIMEOUT_MS)
            .requireOk("read dns records")
        DnsRecords.state(out.stdout).also {
            state = it
            loaded = true
            error = null
        }
    } catch (e: SshException) {
        error = e.uiText()
        null
    }

    /** Saved records merged with staged edits, deletions, and new drafts. */
    fun rows(): List<DnsRecordRow> {
        val s = state ?: return emptyList()
        val saved = s.records.map { r ->
            val path = "dhcp.${r.section}"
            val edited = edits[r.section]
            DnsRecordRow(
                key = path,
                section = r.section,
                draftId = null,
                record = edited ?: r,
                isNew = false,
                changed = edited != null,
                deleting = path in deletions,
            )
        }
        val added = drafts.map { d ->
            DnsRecordRow(
                key = "draft:${d.id}",
                section = null,
                draftId = d.id,
                record = d.record,
                isNew = true,
                changed = true,
                deleting = false,
            )
        }
        return saved + added
    }

    fun addDraft(record: DnsRecord) {
        drafts.add(DnsRecordDraft(nextDraftId++, record))
    }

    fun updateDraft(id: Int, record: DnsRecord) {
        val idx = drafts.indexOfFirst { it.id == id }
        if (idx >= 0) drafts[idx] = DnsRecordDraft(id, record)
    }

    fun removeDraft(id: Int) {
        drafts.removeAll { it.id == id }
    }

    fun editSaved(section: String, record: DnsRecord) {
        val saved = state?.records?.firstOrNull { it.section == section } ?: return
        if (DnsRecords.optionsOf(saved) == DnsRecords.optionsOf(record)) edits.remove(section)
        else edits[section] = record
    }

    fun stageDelete(path: String) {
        if (path !in deletions) deletions.add(path)
    }

    fun undoDelete(path: String) {
        deletions.remove(path)
    }

    fun revert() {
        if (applying) return
        edits.clear()
        deletions.clear()
        drafts.clear()
        error = null
    }

    fun ops(): List<String> = state?.let { DnsRecords.ops(it, edits, deletions, drafts) }.orEmpty()

    fun diffLines(): List<Pair<String, Boolean>> =
        state?.let { DnsRecords.diffLines(it, edits, deletions, drafts) }.orEmpty()

    fun problems(): List<UiText> {
        val s = state ?: return emptyList()
        val all = rows()
        return all.filter { !it.deleting && (it.isNew || it.changed) }
            .mapNotNull { DnsRecords.recordProblem(it.record, it.key, all, s) }
            .distinct()
    }

    suspend fun apply(): Boolean {
        val s = state ?: return false
        if (pendingCount == 0 || applying) return true
        if (problems().isNotEmpty()) return false
        val batch = DnsRecords.ops(s, edits, deletions, drafts)
        val diff = DnsRecords.diffLines(s, edits, deletions, drafts)
        val command = try {
            Commands.dnsRecordsApply(batch)
        } catch (_: IllegalArgumentException) {
            return applied(false, UiText.res(R.string.dns_outcome_refused))
        }
        val appliedEdits = edits.toMap()
        val appliedDeletions = deletions.toList()
        val appliedDrafts = drafts.toList()
        val probeName = (appliedDrafts.map { it.record } + appliedEdits.values)
            .firstOrNull { it.type == DnsRecordType.HOSTNAME || it.type == DnsRecordType.CNAME }
            ?.let { if (it.type == DnsRecordType.HOSTNAME) DnsRecords.expandedName(it.name, s) else it.name.trim() }

        applying = true
        error = null
        outcome = null
        var journal: JournalHandle? = null
        return try {
            try {
                beforeApply?.invoke()
            } catch (e: SshException) {
                return applied(false, UiText.res(R.string.dns_outcome_snapshot_failed, e.uiText()))
            }
            val jLines = JournalTitles.diff(diff)
            journal = session.journal?.let { j ->
                j.begin(
                    JournalArea.Network,
                    UiText.res(R.string.dnsrec_title),
                    JournalTitles.of(UiText.res(R.string.dnsrec_title), jLines),
                    jLines,
                    listOf("uci commit dhcp && /etc/init.d/dnsmasq restart"),
                )
            }?.closeOnCancel()
            val result = try {
                session.execWithInput(command, Commands.dnsRecordsBatch(batch), timeoutMs = DnsStore.WRITE_TIMEOUT_MS)
            } catch (e: SshException) {
                read()
                return applied(false, UiText.res(R.string.dns_outcome_exec_failed, e.uiText()), journal = journal)
            }
            var last: DnsRecordsState? = null
            for (i in 0 until settleTries) {
                if (i > 0) delay(settleStepMs)
                val now = read() ?: continue
                last = now
                if (DnsRecords.matchesAfter(now, appliedEdits, appliedDeletions, appliedDrafts)) {
                    edits.clear(); deletions.clear(); drafts.clear()
                    val msg = probeName?.let { readBackLookup(it) }
                        ?: UiText.plural(R.plurals.dnsrec_applied_count, now.records.size, now.records.size)
                    return applied(true, msg, journal = journal)
                }
            }
            val exit = if (result.ok) null
            else said(result)?.let { UiText.res(R.string.dns_outcome_exit_said, result.exitCode, it) }
                ?: UiText.res(R.string.dns_outcome_exit, result.exitCode)
            val head = if (last == null) {
                UiText.res(R.string.dns_outcome_reread_failed, error ?: UiText.res(R.string.dns_value_unknown))
            } else {
                UiText.res(R.string.dnsrec_outcome_not_applied)
            }
            val msg = if (exit == null) head else UiText.res(R.string.common_sentences_2, head, exit)
            applied(false, msg, if (result.ok) null else result.exitCode, journal)
        } finally {
            applying = false
        }
    }

    fun startApply(): Deferred<Boolean> {
        val done = CompletableDeferred<Boolean>()
        scope.launch { done.complete(apply()) }
        return done
    }

    private suspend fun readBackLookup(name: String): UiText? {
        if (DiagTarget.check(name) !is TargetCheck.Ok) return null
        val out = try {
            session.exec(Commands.dnsLookup(name), timeoutMs = DnsStore.LOOKUP_TIMEOUT_MS)
        } catch (_: SshException) {
            return null
        }
        val lookup = Dns.lookup(name, out.stdout)
        return if (lookup.ok) UiText.res(R.string.dnsrec_applied_answers, name, lookup.addresses.first()) else null
    }

    private fun applied(kept: Boolean, message: UiText, exitCode: Int? = null, journal: JournalHandle? = null): Boolean {
        outcome = DnsOutcome(kept, message)
        journal?.let {
            if (kept) it.kept(readBack = message, rollback = UiText.res(R.string.common_rollback_none))
            else it.failed(message, exitCode = exitCode)
        }
        afterApply?.invoke(kept)
        return kept
    }

    private fun said(result: ExecResult): String? =
        result.stderr.ifBlank { result.stdout }.lines().map { it.trim() }
            .filter { it.isNotEmpty() }.joinToString(" ").takeLast(240).ifEmpty { null }
}
