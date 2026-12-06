package com.vivekkaushik.wrtpulse.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.IpMath
import com.vivekkaushik.wrtpulse.ops.Lease
import com.vivekkaushik.wrtpulse.ops.Parsers
import com.vivekkaushik.wrtpulse.ops.Parsers.FirewallConfig
import com.vivekkaushik.wrtpulse.ops.Parsers.FwEngine
import com.vivekkaushik.wrtpulse.ops.Parsers.FwForward
import com.vivekkaushik.wrtpulse.ops.Parsers.FwRule
import com.vivekkaushik.wrtpulse.ops.Parsers.FwZone
import com.vivekkaushik.wrtpulse.ops.ClientSchedule
import com.vivekkaushik.wrtpulse.ops.SchedWindow
import com.vivekkaushik.wrtpulse.ops.Schedules
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.time.DurationUnit
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlin.time.toDuration

/** A port forward being written, before it has a section. */
data class ForwardDraft(
    val id: Int,
    val name: String,
    val proto: String,
    val srcPort: String,
    val destIp: String,
    /** Empty means the same as [srcPort]. */
    val destPort: String,
    val src: String = "wan",
    val dest: String = "lan",
    /** Set when this draft replaces an existing section rather than adding one. */
    val replaces: String? = null,
)

/** A traffic rule being written. Weekdays in fw4's three-letter form. */
data class RuleDraft(
    val id: Int,
    val name: String,
    val src: String,
    val dest: String,
    val proto: String,
    val srcIp: String,
    val destIp: String,
    val destPort: String,
    val target: String,
    val weekdays: List<String>,
    val startTime: String,
    val stopTime: String,
)

/**
 * What an Apply of a schedule found when it read the router back: what to say, whether it is good
 * news, and the clients whose schedules it carried. [unsettled] when the router's watcher may yet
 * put the old firewall back: a later read that finds it did adds that here.
 */
data class ScheduleOutcome(
    val ok: Boolean,
    val lines: List<String>,
    val macs: Set<String> = emptySet(),
    val unsettled: Boolean = false,
)

/** The exposed host, as the DMZ tab edits it. */
data class DmzDraft(
    val enabled: Boolean,
    val targetIp: String,
    val src: String,
    /** Ports the DMZ leaves alone. The router's SSH is always among them. */
    val except: List<Int>,
)

/**
 * The firewall section — design screens 31 to 37.
 *
 * fw4 is configuration all the way down, so every tab here is staged uci edits over one
 * read of `/etc/config/firewall`, reviewed as a diff and applied in one batch. The apply is
 * rollback-armed: a rule that rejects the phone's own SSH is the one mistake this section
 * can make that this section cannot then undo, so the router undoes it on its own unless
 * the app comes back within [ROLLBACK_SECONDS] to say the link survived.
 */
class FirewallStore(private val session: RouterSession) {

    var config by mutableStateOf(FirewallConfig()); private set
    var engine by mutableStateOf<FwEngine?>(null); private set
    var leases by mutableStateOf<List<Lease>>(emptyList()); private set

    /** Ports the router itself listens on — what a forward must not take. */
    var listening by mutableStateOf<Set<Int>>(emptySet()); private set

    var loaded by mutableStateOf(false); private set
    var loading by mutableStateOf(false); private set
    var applying by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var notice by mutableStateOf<String?>(null); private set

    /** The watcher fired on the last apply: the router put the old rules back. */
    var rolledBack by mutableStateOf(false); private set

    /** Told how each apply ended: true when the router kept it, false when it failed or rolled back. */
    var afterApply: ((kept: Boolean) -> Unit)? = null

    // ---- staging ----

    /** Scalar edits: uci path → (saved, staged). */
    val staged = mutableStateMapOf<String, Pair<String, String>>()

    /** Whole sections to remove, as `firewall.<section>`. */
    val deletions = mutableStateListOf<String>()

    val forwardDrafts = mutableStateListOf<ForwardDraft>()
    val ruleDrafts = mutableStateListOf<RuleDraft>()

    /** Zone pairs to allow that have no `forwarding` section yet, as src to dest. */
    val forwardingDrafts = mutableStateListOf<Pair<String, String>>()

    /** The DMZ as staged; null means untouched since the last load. */
    var dmzDraft by mutableStateOf<DmzDraft?>(null); private set

    /** Each client's bedtime windows as uci holds them, by MAC ([Parsers.schedules]). */
    var schedules by mutableStateOf<Map<String, ClientSchedule>>(emptyMap()); private set

    /** Every `wrtpulse_sched_*` rule section uci holds, read as a window or not: what an edit sweeps. */
    private var schedSections: Set<String> = emptySet()

    /**
     * Each client's windows as staged, by MAC: the whole list as it is to be. A client is here
     * only while its list differs from uci's. While it is, the list owns the sections of the
     * windows it changes: an edit or delete of one of those staged in Firewall › Rules is left
     * out of the batch, and the review says so.
     */
    val scheduleDrafts = mutableStateMapOf<String, List<SchedWindow>>()

    /**
     * Each staged client's windows as uci held them when its draft was started: what the draft was
     * built from. While it is staged, a read that finds them changed is named in the review.
     */
    private val scheduleBase = mutableMapOf<String, List<SchedWindow>>()

    /** What the last Apply of a schedule found when it read the router back; null before one. */
    var scheduleOutcome by mutableStateOf<ScheduleOutcome?>(null); private set

    /**
     * The counter behind `wrtpulse_fwd_N` / `wrtpulse_rule_N`. Seeded past whatever the router
     * already carries on every read — see [seedNextId] — because it used to start at 1 in each
     * new store, and a store is rebuilt whenever the session changes. The second forward added
     * after any switch away from the Main scaffold was written straight over the first, which
     * kept whichever options the new draft did not set: `dest_port` is only emitted when it
     * differs from `src_dport`, so the survivor quietly forwarded to the old internal port.
     */
    private var nextId = 1

    /**
     * Moves [nextId] past every `wrtpulse_*_N` section already on the router. Named sections are
     * the only ones that can collide — anonymous `@redirect[i]` sections carry no name to reuse —
     * so only those are scanned, and anything that does not end in a number is ignored rather
     * than guessed at.
     */
    private fun seedNextId() {
        val used = (config.forwards.map { it.section } +
            config.rules.map { it.section } +
            config.forwardings.map { it.section })
            .mapNotNull { section ->
                Regex("""^wrtpulse_(?:fwd|rule)_(\d+)$""").find(section)
                    ?.groupValues?.get(1)?.toIntOrNull()
            }
        nextId = maxOf(nextId, (used.maxOrNull() ?: 0) + 1)
    }

    val pendingCount: Int
        get() = staged.keys.count { !owned(it) } + deletions.count { !owned(it) } + forwardDrafts.size + ruleDrafts.size +
            forwardingDrafts.size + (if (dmzChanged) 1 else 0) + scheduleDrafts.keys.sumOf { schedulePending(it) }

    // ---- reading ----

    /** Reads the firewall. False when it did not: another read was running, or the link failed. */
    suspend fun load(): Boolean {
        if (loading) return false
        loading = true
        return try {
            val out = session.exec(
                Commands.FIREWALL_STATE + "; echo ${Commands.SECTION} last; ${Commands.FIREWALL_LAST}",
                timeoutMs = 30_000,
            )
            ingest(Parsers.sections(out.stdout))
            true
        } catch (e: SshException) {
            error = "Couldn't read the firewall: ${e.message}"
            false
        } finally {
            loading = false
        }
    }

    /** The parsed sections of [Commands.FIREWALL_STATE] — split out so tests can feed them in. */
    internal fun ingest(parts: Map<String, String>) {
        val uci = Parsers.uciShow(parts["firewall"].orEmpty())
        config = Parsers.firewallConfig(uci)
        schedules = Parsers.schedules(uci)
        schedSections = uci.entries
            .filter { it.key.startsWith("firewall.${Schedules.PREFIX}") && it.key.count { c -> c == '.' } == 1 }
            .map { it.key.removePrefix("firewall.") }
            .filter { Schedules.parseSection(it) != null }
            .toSet()
        // A draft the router now holds anyway (applied from elsewhere) is no longer a change. Not
        // while an Apply runs: until the app confirms it, the router may yet put the old file
        // back, and the draft is what would be applied again. An Apply nothing confirmed runs on
        // until the router's watcher has decided, so any read after it is one that can tell.
        if (!applying) {
            scheduleDrafts.keys.toList().forEach { mac -> if (scheduleDrafts[mac] == savedSchedule(mac)) revertSchedule(mac) }
        }
        seedNextId()
        engine = Parsers.firewallEngine(parts)
        leases = Parsers.leases(parts["leases"].orEmpty())
        listening = Parsers.listeningPorts(parts["listen"].orEmpty())
        if (parts["last"].orEmpty().contains("rolled-back")) {
            rolledBack = true
            notice = "The router put the old rules back after the last apply — the app could not reach it in time."
            // When the last Apply was a schedule's and ended without the router's word, this read
            // has it. It is told with that Apply's outcome, so only its clients' editors show it.
            scheduleOutcome?.takeIf { it.unsettled }?.let {
                scheduleOutcome = it.copy(lines = it.lines + WATCHER_PUT_IT_BACK, unsettled = false)
            }
        }
        error = null
        loaded = true
    }

    // ---- what the tabs show: saved state with staged edits laid over it ----

    private fun value(path: String, saved: String): String = staged[path]?.second ?: saved

    private fun bool(path: String, saved: Boolean): Boolean =
        staged[path]?.let { it.second == "1" } ?: saved

    fun isDeleting(section: String) = "firewall.$section" in deletions

    /** Forwards as the list renders them: saved rows with edits laid over, then drafts. */
    fun forwardRows(): List<FwForward> = config.forwards
        .filter { !it.isDmz && !isDeleting(it.section) && forwardDrafts.none { d -> d.replaces == it.section } }
        .map { f ->
            f.copy(enabled = bool("firewall.${f.section}.enabled", f.enabled))
        } + forwardDrafts.map { d ->
        FwForward(
            section = draftSection(d),
            name = d.name, src = d.src, dest = d.dest, proto = d.proto,
            srcPort = d.srcPort, destIp = d.destIp, destPort = d.destPort, enabled = true,
        )
    }

    fun ruleRows(): List<FwRule> = config.rules
        .filter { !isDeleting(it.section) }
        .map { r -> r.copy(enabled = bool("firewall.${r.section}.enabled", r.enabled)) } +
        ruleDrafts.map { d ->
            FwRule(
                section = "wrtpulse_rule_${d.id}",
                name = d.name, src = d.src, dest = d.dest, proto = d.proto,
                srcIp = d.srcIp, destIp = d.destIp, destPort = d.destPort, target = d.target,
                enabled = true, weekdays = d.weekdays, startTime = d.startTime, stopTime = d.stopTime,
                family = "",
            )
        }

    fun zoneRows(): List<FwZone> = config.zones.map { z ->
        val p = "firewall.${z.section}"
        z.copy(
            input = value("$p.input", z.input),
            output = value("$p.output", z.output),
            forward = value("$p.forward", z.forward),
            masq = bool("$p.masq", z.masq),
            mtuFix = bool("$p.mtu_fix", z.mtuFix),
        )
    }

    /** Whether [src] may reach [dest], staged state included. */
    fun forwardingAllowed(src: String, dest: String): Boolean {
        val saved = config.forwardings.firstOrNull { it.src == src && it.dest == dest }
        if (saved != null && !isDeleting(saved.section)) return true
        return (src to dest) in forwardingDrafts
    }

    fun defaults(): Parsers.FwDefaults {
        val d = config.defaults
        val p = "firewall.${d.section}"
        return d.copy(
            input = value("$p.input", d.input),
            output = value("$p.output", d.output),
            forward = value("$p.forward", d.forward),
            synFlood = bool("$p.syn_flood", d.synFlood),
            dropInvalid = bool("$p.drop_invalid", d.dropInvalid),
            flowOffloading = bool("$p.flow_offloading", d.flowOffloading),
            flowOffloadingHw = bool("$p.flow_offloading_hw", d.flowOffloadingHw),
        )
    }

    /** The default `Allow-Ping` rule, when the config still has one. */
    fun pingRule(): FwRule? = config.rules.firstOrNull {
        it.src == "wan" && it.proto == "icmp" && it.target == "ACCEPT" &&
            (it.name.equals("Allow-Ping", ignoreCase = true) || it.name.isEmpty())
    }

    /** Whether the router answers ping from the WAN, staged state included. */
    fun wanPing(): Boolean {
        val rule = pingRule() ?: return false
        return !isDeleting(rule.section) && bool("firewall.${rule.section}.enabled", rule.enabled)
    }

    /** The DMZ as it stands: the staged draft, else what the config has. */
    fun dmz(): DmzDraft {
        dmzDraft?.let { return it }
        val saved = config.forwards.filter { it.isDmz }
        val first = saved.firstOrNull()
        return DmzDraft(
            enabled = first != null && first.enabled,
            targetIp = first?.destIp.orEmpty(),
            src = first?.src ?: "wan",
            except = savedDmzExcept(saved),
        )
    }

    /** [setDmz] drops a draft equal to what is saved, so any draft at all is a change. */
    private val dmzChanged: Boolean get() = dmzDraft != null

    private fun savedDmz(): DmzDraft {
        val saved = config.forwards.filter { it.isDmz }
        val first = saved.firstOrNull()
        return DmzDraft(
            enabled = first != null && first.enabled,
            targetIp = first?.destIp.orEmpty(),
            src = first?.src ?: "wan",
            except = savedDmzExcept(saved),
        )
    }

    // ---- staging ----

    private fun stage(path: String, saved: String, wanted: String) {
        if (wanted == saved) staged.remove(path) else staged[path] = saved to wanted
    }

    fun toggleForward(section: String) {
        val f = config.forwards.firstOrNull { it.section == section } ?: return
        val path = "firewall.$section.enabled"
        stage(path, if (f.enabled) "1" else "0", if (bool(path, f.enabled)) "0" else "1")
    }

    fun toggleRule(section: String) {
        val r = config.rules.firstOrNull { it.section == section } ?: return
        val path = "firewall.$section.enabled"
        stage(path, if (r.enabled) "1" else "0", if (bool(path, r.enabled)) "0" else "1")
    }

    fun deleteSection(section: String) {
        val path = "firewall.$section"
        if (path !in deletions) deletions.add(path)
        staged.keys.filter { it.startsWith("$path.") }.forEach { staged.remove(it) }
    }

    fun undoDelete(section: String) = deletions.remove("firewall.$section")

    fun removeDraft(id: Int) {
        forwardDrafts.removeAll { it.id == id }
        ruleDrafts.removeAll { it.id == id }
    }

    /** The draft behind a row of [forwardRows], when the row is one — including an edit of a saved forward. */
    fun forwardDraftFor(section: String): ForwardDraft? = forwardDrafts.firstOrNull { draftSection(it) == section }

    fun ruleDraftFor(section: String): RuleDraft? = ruleDrafts.firstOrNull { "wrtpulse_rule_${it.id}" == section }

    /**
     * Takes a forward row off the list. A draft is simply dropped — an edit of a saved forward
     * included, which puts the saved one back — and a saved section is staged for deletion.
     */
    fun removeForward(section: String) {
        val draft = forwardDraftFor(section)
        if (draft != null) forwardDrafts.remove(draft) else deleteSection(section)
    }

    fun removeRule(section: String) {
        val draft = ruleDraftFor(section)
        if (draft != null) ruleDrafts.remove(draft) else deleteSection(section)
    }

    fun newForwardDraft(replaces: FwForward? = null): ForwardDraft = ForwardDraft(
        id = nextId++,
        name = replaces?.name.orEmpty(),
        proto = replaces?.proto ?: "tcp",
        srcPort = replaces?.srcPort.orEmpty(),
        destIp = replaces?.destIp.orEmpty(),
        destPort = replaces?.destPort.orEmpty(),
        src = replaces?.src ?: "wan",
        dest = replaces?.dest ?: "lan",
        replaces = replaces?.section,
    )

    /** Stages a forward once it passes [forwardProblem]. Returns the problem otherwise. */
    fun stageForward(draft: ForwardDraft): String? {
        forwardProblem(draft)?.let { return it }
        forwardDrafts.removeAll { it.id == draft.id }
        forwardDrafts.add(draft)
        return null
    }

    fun newRuleDraft(): RuleDraft = RuleDraft(
        id = nextId++, name = "", src = "lan", dest = "wan", proto = "tcp udp",
        srcIp = "", destIp = "", destPort = "", target = "REJECT",
        weekdays = emptyList(), startTime = "", stopTime = "",
    )

    fun stageRule(draft: RuleDraft): String? {
        ruleProblem(draft)?.let { return it }
        ruleDrafts.removeAll { it.id == draft.id }
        ruleDrafts.add(draft)
        return null
    }

    fun setZonePolicy(section: String, direction: String, policy: String) {
        val z = config.zones.firstOrNull { it.section == section } ?: return
        val saved = when (direction) { "input" -> z.input; "output" -> z.output; else -> z.forward }
        stage("firewall.$section.$direction", saved, policy)
    }

    fun setZoneFlag(section: String, option: String, on: Boolean) {
        val z = config.zones.firstOrNull { it.section == section } ?: return
        val saved = if (option == "masq") z.masq else z.mtuFix
        stage("firewall.$section.$option", if (saved) "1" else "0", if (on) "1" else "0")
    }

    /** Flips whether [src] may reach [dest] — a `forwarding` section added or removed. */
    fun toggleForwarding(src: String, dest: String) {
        val saved = config.forwardings.firstOrNull { it.src == src && it.dest == dest }
        when {
            saved != null && !isDeleting(saved.section) -> deleteSection(saved.section)
            saved != null -> undoDelete(saved.section)
            (src to dest) in forwardingDrafts -> forwardingDrafts.remove(src to dest)
            else -> forwardingDrafts.add(src to dest)
        }
    }

    fun setDefault(direction: String, policy: String) {
        val d = config.defaults
        val saved = when (direction) { "input" -> d.input; "output" -> d.output; else -> d.forward }
        stage("firewall.${d.section}.$direction", saved, policy)
    }

    fun setDefaultFlag(option: String, on: Boolean) {
        val d = config.defaults
        val saved = when (option) {
            "syn_flood" -> d.synFlood
            "drop_invalid" -> d.dropInvalid
            "flow_offloading" -> d.flowOffloading
            "flow_offloading_hw" -> d.flowOffloadingHw
            else -> false
        }
        stage("firewall.${d.section}.$option", if (saved) "1" else "0", if (on) "1" else "0")
    }

    /** Toggles the Allow-Ping rule; a config without one gets one when turning it on. */
    fun setWanPing(on: Boolean) {
        val rule = pingRule()
        if (rule != null) {
            if (isDeleting(rule.section)) undoDelete(rule.section)
            stage("firewall.${rule.section}.enabled", if (rule.enabled) "1" else "0", if (on) "1" else "0")
            return
        }
        if (on) {
            ruleDrafts.removeAll { it.name == "Allow-Ping" }
            ruleDrafts.add(
                RuleDraft(
                    id = nextId++, name = "Allow-Ping", src = "wan", dest = "", proto = "icmp",
                    srcIp = "", destIp = "", destPort = "", target = "ACCEPT",
                    weekdays = emptyList(), startTime = "", stopTime = "",
                )
            )
        } else {
            ruleDrafts.removeAll { it.name == "Allow-Ping" }
        }
    }

    fun setDmz(draft: DmzDraft) {
        // The router's SSH port is never exposed through the DMZ: with the app reaching the
        // router from the WAN side, that is the lockout this whole section guards against.
        val except = (draft.except + SSH_PORT).filter { it in 1..65535 }.distinct().sorted()
        dmzDraft = draft.copy(except = except)
        if (dmzDraft == savedDmz()) dmzDraft = null
    }

    // ---- bedtime schedules ----

    /** A client's name by MAC, for what an Apply of its schedule reports; null leaves the MAC. */
    var clientName: (String) -> String? = { null }

    fun savedSchedule(mac: String): List<SchedWindow> = schedules[mac.lowercase()]?.windows.orEmpty()

    /** [mac]'s windows as they will be: the staged list, else uci's. */
    fun schedule(mac: String): List<SchedWindow> = scheduleDrafts[mac.lowercase()] ?: savedSchedule(mac)

    /** Stages [windows] as [mac]'s whole schedule. A list equal to uci's unstages it. */
    fun stageSchedule(mac: String, windows: List<SchedWindow>) {
        val m = mac.lowercase()
        val list = windows.sortedBy { it.n }
        if (list == savedSchedule(m)) {
            revertSchedule(m)
        } else {
            if (m !in scheduleDrafts) scheduleBase[m] = savedSchedule(m)
            scheduleDrafts[m] = list
        }
    }

    /** Drops [mac]'s staged schedule, and nothing else that is staged. */
    fun revertSchedule(mac: String) {
        scheduleDrafts.remove(mac.lowercase())
        scheduleBase.remove(mac.lowercase())
    }

    /**
     * A window number [mac] has nowhere: not among uci's sections — read as a window or not — nor
     * among those staged. A reused number would rewrite another window's rules (see [seedNextId]).
     */
    fun nextWindowNumber(mac: String): Int {
        val m12 = Schedules.mac12(mac)
        val used = schedSections.mapNotNull { Schedules.parseSection(it) }.filter { Schedules.mac12(it.first) == m12 }.map { it.second } +
            savedSchedule(mac).map { it.n } + scheduleDrafts[mac.lowercase()].orEmpty().map { it.n }
        return (used.maxOrNull() ?: 0) + 1
    }

    /** Every section uci holds for [mac]'s window [n]: both halves, whether or not they read as its. */
    private fun windowSections(mac: String, n: Int): List<String> {
        val m12 = Schedules.mac12(mac)
        return schedSections.filter { s ->
            Schedules.parseSection(s)?.let { Schedules.mac12(it.first) == m12 && it.second == n } == true
        }.sorted()
    }

    /**
     * A section of a window a staged schedule changes: the staged list decides it, not an edit
     * from elsewhere. The client's other windows are not the schedule's to hold, so an edit of
     * one of their sections goes out with the batch.
     */
    private fun owned(path: String): Boolean {
        val section = path.removePrefix("firewall.").substringBefore('.')
        val (mac, n, _) = Schedules.parseSection(section) ?: return false
        return n in changedWindows(mac)
    }

    /** The windows [mac]'s staged schedule changes against uci: gone, switched, or written afresh. */
    private fun changedWindows(mac: String): Set<Int> {
        val wanted = scheduleDrafts[mac]?.associateBy { it.n } ?: return emptySet()
        val saved = savedSchedule(mac).associateBy { it.n }
        return (saved.keys + wanted.keys).filterTo(mutableSetOf()) { saved[it] != wanted[it] }
    }

    /** One client's part of the batch: switches flipped (path → saved to staged), sections removed and added. */
    private class SchedBatch(
        val switches: List<Pair<String, Pair<String, String>>> = emptyList(),
        val removals: List<String> = emptyList(),
        val additions: List<Triple<String, String, List<Pair<String, String>>>> = emptyList(),
    ) {
        /** The sections it touches, each once: a rewritten section is one change. */
        val sections: Set<String>
            get() = (switches.map { it.first.removePrefix("firewall.").substringBefore('.') } +
                removals.map { it.removePrefix("firewall.") } + additions.map { it.first }).toSet()
    }

    /**
     * Window by window against uci: a window gone takes every section of its number; one whose
     * switch alone moved flips `enabled` on its own sections and nothing else; any other change
     * sweeps its sections and writes them afresh; one that is the same is left alone.
     */
    private fun scheduleBatch(mac: String): SchedBatch {
        val desired = scheduleDrafts[mac] ?: return SchedBatch()
        val saved = savedSchedule(mac).associateBy { it.n }
        val wanted = desired.associateBy { it.n }
        val onRouter = schedules[mac]?.rules.orEmpty()
        val switches = mutableListOf<Pair<String, Pair<String, String>>>()
        val removals = mutableListOf<String>()
        val additions = mutableListOf<Triple<String, String, List<Pair<String, String>>>>()
        (saved.keys + wanted.keys).sorted().forEach { n ->
            val s = saved[n]
            val d = wanted[n]
            when {
                d == null -> removals += windowSections(mac, n).map { "firewall.$it" }
                s == d -> Unit
                s != null && s.copy(enabled = d.enabled) == d -> onRouter.filter { it.n == n }.forEach { r ->
                    val want = if (d.enabled) "1" else "0"
                    val was = if (r.enabled) "1" else "0"
                    if (want != was) switches += "firewall.${r.section}.enabled" to (was to want)
                }
                else -> {
                    removals += windowSections(mac, n).map { "firewall.$it" }
                    Schedules.rules(mac, d).forEach { r -> additions += Triple(r.section, "rule", Schedules.options(mac, d, r)) }
                }
            }
        }
        return SchedBatch(switches, removals, additions)
    }

    /**
     * How many sections [mac]'s staged schedule touches: what its pending bar counts. A window
     * that cannot be written yet counts too, so its problem is what stops Apply rather than a
     * batch with nothing in it.
     */
    fun schedulePending(mac: String): Int {
        val m = mac.lowercase()
        return scheduleBatch(m).sections.size + scheduleDrafts[m].orEmpty().count { Schedules.problem(it) != null }
    }

    /** The batch writes bedtime rules, so it gets fw4's dry run and a read of the live ruleset after. */
    val checksSchedules: Boolean get() = scheduleDrafts.keys.any { schedulePending(it) > 0 }

    private fun scheduleSwitches(): List<Pair<String, Pair<String, String>>> =
        scheduleDrafts.keys.sorted().flatMap { scheduleBatch(it).switches }

    fun revert() {
        staged.clear()
        deletions.clear()
        forwardDrafts.clear()
        ruleDrafts.clear()
        forwardingDrafts.clear()
        dmzDraft = null
        scheduleDrafts.clear()
        scheduleBase.clear()
        error = null
    }

    // ---- validation ----

    /**
     * Why a forward may not be staged. The first reason is the design's collision guard:
     * an external port the router itself listens on is taken from the router, and if that
     * port is SSH the app is what gets locked out.
     */
    fun forwardProblem(draft: ForwardDraft): String? {
        val ext = draft.srcPort.trim().toIntOrNull()
        if (ext == null || ext !in 1..65535) return "External port has to be 1–65535."
        val int = draft.destPort.trim().ifEmpty { draft.srcPort.trim() }.toIntOrNull()
        if (int == null || int !in 1..65535) return "Internal port has to be 1–65535."
        if (IpMath.parse(draft.destIp.trim()) == null) return "Internal IP is not an IPv4 address."
        if (ext in listening) {
            return if (ext == SSH_PORT) {
                "Port $ext is the router's own SSH (Dropbear). Forwarding it will lock this app out — pick another external port."
            } else {
                "Port $ext is one the router itself listens on — forwarding it takes it from the router."
            }
        }
        val clash = forwardRows().firstOrNull {
            it.section != draft.replaces && it.section != draftSection(draft) &&
                it.srcPort == draft.srcPort.trim() && it.src == draft.src && protoOverlap(it.proto, draft.proto)
        }
        if (clash != null) return "Port ${draft.srcPort} is already forwarded by ${clash.name.ifEmpty { clash.section }}."
        return null
    }

    /** The port to offer instead when the chosen one collides — the design's "use 2222". */
    fun suggestPort(taken: Int): Int {
        val used = listening + forwardRows().mapNotNull { it.srcPort.toIntOrNull() }
        var candidate = if (taken < 1000) taken * 100 + taken else taken + 1
        while (candidate in used || candidate > 65535) candidate = if (candidate > 65535) 1024 else candidate + 1
        return candidate
    }

    fun ruleProblem(draft: RuleDraft): String? {
        if (draft.src.isEmpty() && draft.dest.isEmpty()) return "A rule needs a source or a destination zone."
        if (draft.destPort.isNotEmpty() && draft.destPort.split(' ', ',').any { p ->
                val range = p.trim().split('-')
                range.size !in 1..2 || range.any { it.toIntOrNull()?.let { n -> n !in 1..65535 } ?: true }
            }
        ) return "Ports have to be 1–65535, or a range like 6000-6010."
        if (draft.srcIp.isNotEmpty() && !cidrOk(draft.srcIp)) return "Source IP is not an IPv4 address or CIDR."
        if (draft.destIp.isNotEmpty() && !cidrOk(draft.destIp)) return "Destination IP is not an IPv4 address or CIDR."
        val start = draft.startTime.takeIf { it.isNotEmpty() }?.let { Parsers.clockMinutes(it) ?: return "Start time has to be HH:MM." }
        val stop = draft.stopTime.takeIf { it.isNotEmpty() }?.let { Parsers.clockMinutes(it) ?: return "Stop time has to be HH:MM." }
        if ((start == null) != (stop == null)) return "A schedule needs both a start and a stop time."
        if (draft.weekdays.any { it !in WEEKDAYS }) return "Weekdays have to be Mon–Sun."
        return null
    }

    /** What stops the batch from being sent at all. */
    fun problems(): List<String> = buildList {
        val d = dmzDraft
        if (d != null && d.enabled && IpMath.parse(d.targetIp) == null) add("The DMZ host is not an IPv4 address.")
        scheduleDrafts.entries.sortedBy { it.key }.forEach { (mac, windows) ->
            windows.forEach { w ->
                Schedules.problem(w)?.let { add("${clientName(mac) ?: mac} · ${w.label.ifEmpty { "window ${w.n}" }}: $it") }
            }
        }
    }

    // ---- the batch ----

    private fun draftSection(d: ForwardDraft) = d.replaces ?: "wrtpulse_fwd_${d.id}"

    /**
     * The section a forward draft is written to. An edit keeps a named section's name, but an
     * anonymous one cannot be written back to its `@redirect[i]`: the batch deletes the old
     * section first, and after that the index names the next redirect along, which the edit
     * would then be poured over. It gets a name of its own instead.
     */
    private fun writtenSection(d: ForwardDraft) =
        d.replaces?.takeUnless { Commands.isAnonymousSection(it) } ?: "wrtpulse_fwd_${d.id}"

    private fun forwardOptions(d: ForwardDraft): List<Pair<String, String>> = buildList {
        add("name" to d.name.trim().ifEmpty { "Forward ${d.srcPort.trim()}" })
        add("src" to d.src)
        add("src_dport" to d.srcPort.trim())
        add("dest" to d.dest)
        add("dest_ip" to d.destIp.trim())
        val dp = d.destPort.trim()
        if (dp.isNotEmpty() && dp != d.srcPort.trim()) add("dest_port" to dp)
        add("proto" to d.proto)
        add("target" to "DNAT")
    }

    private fun ruleOptions(d: RuleDraft): List<Pair<String, String>> = buildList {
        add("name" to d.name.trim().ifEmpty { "Rule ${d.id}" })
        if (d.src.isNotEmpty()) add("src" to d.src)
        if (d.dest.isNotEmpty()) add("dest" to d.dest)
        if (d.proto.isNotEmpty()) add("proto" to d.proto)
        if (d.srcIp.isNotEmpty()) add("src_ip" to d.srcIp.trim())
        if (d.destIp.isNotEmpty()) add("dest_ip" to d.destIp.trim())
        if (d.destPort.isNotEmpty()) add("dest_port" to d.destPort.trim())
        add("target" to d.target)
        if (d.weekdays.isNotEmpty()) add("weekdays" to d.weekdays.joinToString(" "))
        if (d.startTime.isNotEmpty()) add("start_time" to d.startTime.trim())
        if (d.stopTime.isNotEmpty()) add("stop_time" to d.stopTime.trim())
    }

    /** New sections as (section, type, options), so ops and the diff agree by construction. */
    private fun additions(): List<Triple<String, String, List<Pair<String, String>>>> = buildList {
        addAll(baseAdditions())
        scheduleDrafts.keys.sorted().forEach { addAll(scheduleBatch(it).additions) }
    }

    private fun baseAdditions(): List<Triple<String, String, List<Pair<String, String>>>> = buildList {
        forwardDrafts.forEach { d -> add(Triple(writtenSection(d), "redirect", forwardOptions(d))) }
        ruleDrafts.forEach { d -> add(Triple("wrtpulse_rule_${d.id}", "rule", ruleOptions(d))) }
        forwardingDrafts.forEach { (src, dest) ->
            add(Triple("wrtpulse_zone_${section(src)}_${section(dest)}", "forwarding", listOf("src" to src, "dest" to dest)))
        }
        dmzDraft?.let { d ->
            if (d.enabled) {
                dmzRanges(d.except).forEachIndexed { i, (from, to) ->
                    add(
                        Triple(
                            FwForward.dmzSection(i + 1), "redirect",
                            listOf(
                                "name" to "DMZ ${d.targetIp}${if (dmzRanges(d.except).size > 1) " · ports $from–$to" else ""}",
                                "src" to d.src,
                                "src_dport" to (if (from == to) "$from" else "$from-$to"),
                                "dest" to "lan",
                                "dest_ip" to d.targetIp.trim(),
                                "proto" to "tcp udp",
                                "target" to "DNAT",
                            ),
                        )
                    )
                }
            }
        }
    }

    /**
     * Sections removed: explicit deletions, replaced forwards, and the old DMZ when it changes —
     * in the order uci needs them, anonymous ones highest index first ([Commands.uciDeleteOrder]).
     */
    private fun removals(): List<String> = Commands.uciDeleteOrder(
        buildList {
            addAll(deletions.filterNot { owned(it) })
            forwardDrafts.mapNotNull { it.replaces }.forEach { add("firewall.$it") }
            if (dmzDraft != null) config.forwards.filter { it.isDmz }.forEach { add("firewall.${it.section}") }
            scheduleDrafts.keys.sorted().forEach { addAll(scheduleBatch(it).removals) }
        }
    )

    /** Staged scalar edits that still apply: an edit of a section the batch removes goes with it. */
    private fun liveEdits(gone: List<String>): List<Map.Entry<String, Pair<String, String>>> = staged.entries
        .filter { e -> gone.none { e.key.startsWith("$it.") } && !owned(e.key) }
        .sortedBy { it.key }

    fun ops(): List<String> {
        val gone = removals()
        val scalars = liveEdits(gone).map { (path, change) ->
            if (change.second.isEmpty()) "delete $path"
            else "set $path='${Commands.escapeValue(change.second)}'"
        } + scheduleSwitches().map { (path, change) -> "set $path='${change.second}'" }
        val adds = additions().flatMap { (name, type, options) ->
            listOf("set firewall.$name=$type") + options.map { (k, v) ->
                "set firewall.$name.$k='${Commands.escapeValue(v)}'"
            }
        }
        // Scalar edits first, while every `@type[i]` still names the section it was read as:
        // after a delete, `@rule[7]` is whatever rule came next. Deletions before the new
        // sections: a replaced forward's old section must not outlive the new one in the same
        // batch, and a DMZ being re-ranged must not briefly have two.
        return scalars + gone.map { "delete $it" } + adds
    }

    /** The batch for review: the same changes as [ops], section for section, in the same order. */
    fun diffLines(): List<Pair<String, Boolean>> = buildList {
        val gone = removals()
        liveEdits(gone).forEach { (path, change) ->
            add("- $path='${change.first}'" to false)
            if (change.second.isNotEmpty()) add("+ $path='${change.second}'" to true)
        }
        scheduleSwitches().forEach { (path, change) ->
            add("- $path='${change.first}'" to false)
            add("+ $path='${change.second}'" to true)
        }
        gone.forEach { add("- $it" to false) }
        additions().forEach { (name, type, options) ->
            add("+ firewall.$name=$type" to true)
            options.forEach { (k, v) -> add("+ firewall.$name.$k='$v'" to true) }
        }
    }

    /** What the reviewer should know that the diff does not say. */
    fun warnings(): List<String> = buildList {
        val d = defaults()
        if (d.input == "ACCEPT") add("Default input ACCEPT answers every unsolicited connection from every zone, the WAN included.")
        zoneRows().filter { it.name == "wan" }.forEach {
            if (it.input == "ACCEPT") add("The wan zone accepts input — the router's own services face the internet.")
            if (!it.masq) add("Masquerade is off on wan: LAN clients lose internet unless the ISP routes your subnet.")
        }
        dmzDraft?.let { if (it.enabled) add("The DMZ host takes every inbound WAN connection not forwarded elsewhere, except ports ${it.except.joinToString(", ")}.") }
        if (deletions.any { path -> config.forwardings.any { "firewall.${it.section}" == path && it.src == "lan" && it.dest == "wan" } }) {
            add("Blocking lan → wan cuts every LAN client off the internet.")
        }
        if (checksSchedules) {
            val d = defaults()
            add(
                "A window does not cut a connection already open when it starts: fw4 lets established " +
                    "connections through ahead of every rule" +
                    // fw4 builds no flow table while flow_offloading is off; the hardware switch rides on it.
                    (if (d.flowOffloading) ", and offloaded flows skip the rules altogether" else "") +
                    ". A stream started before a window carries on until it ends. Apply drops a device's open " +
                    "connections only when one of its windows is in effect as it lands, as a pause does."
            )
        }
        // A staged schedule is the client's whole list as it was then: Apply writes it as it is.
        scheduleDrafts.keys.sorted().filter { m -> schedulePending(m) > 0 && scheduleBase[m]?.let { it != savedSchedule(m) } == true }
            .forEach { mac ->
                add(
                    "${clientName(mac) ?: mac}'s windows on the router changed after this schedule was staged. Apply " +
                        "writes the staged list as it stands, so a window added or changed there since is removed or rewritten."
                )
            }
        // Edits from Firewall › Rules of rules a staged schedule changes: the schedule decides those.
        val leftOut = (staged.keys + deletions).filter { owned(it) }
            .map { it.removePrefix("firewall.").substringBefore('.') }.distinct().sorted()
        if (leftOut.isNotEmpty()) {
            add(
                "Left out of this batch, and dropped by Apply: what Firewall › Rules staged for " +
                    "${leftOut.joinToString(", ")}. A staged schedule changes " +
                    "${if (leftOut.size == 1) "that rule" else "those rules"}, so its windows decide."
            )
        }
    }

    // ---- applying ----

    /**
     * One batch, rollback-armed. The re-read afterwards is the confirmation: if the new
     * rules took the phone's session with them, it never happens, and the router puts the
     * old file back on its own. A batch that writes bedtime rules goes through
     * [applySchedules] instead.
     */
    suspend fun apply(seconds: Int = ROLLBACK_SECONDS): Boolean {
        if (pendingCount == 0 || applying) return true
        problems().firstOrNull()?.let { error = it; return false }
        applying = true
        error = null
        notice = null
        rolledBack = false
        // What a schedule's Apply found is about the last Apply only: one without a schedule
        // clears it, so its rollback is never told under a client's windows.
        scheduleOutcome = null
        // The schedules this batch writes, as the router has to read them back afterwards.
        val expected = scheduleDrafts.filterKeys { schedulePending(it) > 0 }.toMap()
        // The journal entry (#25) is opened with the diff as the sheet shows it now: a kept batch
        // is reverted out of the drafts before the outcome is known.
        val diff = JournalTitles.diff(diffLines())
        // What a cancel finds armed (the batch without schedules; with them the Apply runs to its
        // end): until the confirm has answered, the router's watcher puts the old firewall back.
        var armed = "armed $seconds s · not confirmed; the router's watcher puts the old firewall back"
        val journal = session.journal?.let { j ->
            val schedules = expected.isNotEmpty()
            j.begin(
                area = if (schedules) JournalArea.Clients else JournalArea.Firewall,
                screen = if (schedules) "Clients › Schedule" else "Network › Firewall & security",
                title = if (schedules) {
                    "Bedtime schedule for " + expected.keys.sorted().joinToString(", ") { clientName(it) ?: it }
                } else JournalTitles.of("Firewall", diff),
                diff = diff,
                commands = buildList {
                    if (schedules) add("${Commands.FW4_CHECK}   # dry run; nothing is committed if it fails")
                    add("uci commit firewall && ${Commands.FIREWALL_RELOAD}")
                    add(Commands.FIREWALL_CONFIRM)
                },
            ).closeOnCancel { armed }
        }
        // It runs to its end even if the screen that started it goes: a tap on another tab
        // disposes the schedule editor and cancels its scope, and stopping between the commit
        // and the confirm would leave the watcher to put the old firewall back with nobody told.
        // RootPasswordStore.change holds on for the same reason.
        if (expected.isNotEmpty()) return withContext(NonCancellable) { applySchedules(expected, seconds, journal) }
        val script = Commands.firewallApply(ops(), seconds)
        return try {
            session.exec(script, timeoutMs = 60_000).requireOk("uci batch")
            load()
            session.exec(Commands.FIREWALL_CONFIRM, timeoutMs = 15_000)
            armed = "armed $seconds s · disarmed"
            revert()
            notice = "Applied — rollback disarmed"
            journal?.kept(readBack = "firewall re-read as staged", rollback = "armed $seconds s · disarmed")
            afterApply?.invoke(true)
            true
        } catch (e: SshException) {
            error = e.message
            checkRollback()
            if (rolledBack) journal?.rolledBack(e.message, rollback = "armed $seconds s · the router put the old file back")
            else journal?.failed(e.message, rollback = "armed $seconds s")
            afterApply?.invoke(false)
            false
        } finally {
            applying = false
        }
    }

    /**
     * [apply] for a batch that writes bedtime rules, [expected] by client: fw4's dry run before
     * the commit, then the re-read as the verdict, then the confirm. When the app has no verdict,
     * cannot put the old firewall back itself, or does not get its confirm in first (the link
     * drops, the re-read or the rollback fails, the watcher wakes before the confirm), the router's
     * watcher decides, and the Apply waits for it (`settle`).
     */
    private suspend fun applySchedules(expected: Map<String, List<SchedWindow>>, seconds: Int, journal: JournalHandle?): Boolean {
        // What uci held before the batch: the read-back holds the windows that differ from it.
        val before = expected.keys.associateWith { savedSchedule(it) }
        val script = Commands.firewallApply(ops(), seconds, check = true)
        val name: (String) -> String = { mac -> clientName(mac) ?: mac }
        // [oldBack]: a read found the old firewall in place (the app's rollback said so, or uci
        // holds the windows as they were). Said by the caller, never guessed from the sentences:
        // "could not put the old firewall back" and "nothing put the old firewall back" are not.
        fun failed(lines: List<String>, unsettled: Boolean = false, oldBack: Boolean = false, kept: Boolean = false): Boolean {
            error = lines.first()
            scheduleOutcome = ScheduleOutcome(false, lines, expected.keys, unsettled)
            val why = lines.joinToString(" ")
            if (oldBack) {
                journal?.rolledBack(why, rollback = "armed $seconds s · the old firewall is back")
            } else {
                val rollback = when {
                    unsettled -> "armed $seconds s · outcome unknown"
                    kept -> "armed $seconds s · the router kept the new rules"
                    else -> "armed $seconds s"
                }
                journal?.failed(why, exitCode = null, rollback = rollback)
            }
            afterApply?.invoke(false)
            return false
        }
        // What the read-back found wrong, once it has run; and whether it ran and found nothing.
        // Only a batch that passed it is good news when the router turns out to have kept it.
        var problems = emptyList<String>()
        var verified = false

        // Nothing confirmed the batch, which may be committed, so the router's watcher decides: it
        // wakes `seconds` after Apply and puts the old file back unless a confirm got there first.
        // Wait until it has, and a moment for its copy and reload, counted from [since] (always
        // later than the watcher was armed). Until then Apply is held and the drafts are kept,
        // both by `applying`: a read meanwhile cannot let the draft go, and a second Apply cannot
        // copy this batch over the file the watcher puts back. Then one read says which way it
        // went, from uci itself: `last` is read once, and another read may have taken it.
        suspend fun settle(lead: List<String>, since: TimeMark): Boolean {
            val wait = (seconds + SETTLE_MARGIN_SECONDS).toDuration(DurationUnit.SECONDS) - since.elapsedNow()
            val waiting = "Waiting for the router's watcher, which puts the old firewall back $seconds s after Apply " +
                "unless the confirm got there, then reading the firewall again."
            error = "${lead.first()} $waiting"
            scheduleOutcome = ScheduleOutcome(false, lead + waiting, expected.keys)
            if (wait.isPositive()) delay(wait)
            while (loading) delay(50)
            val read = load()
            return when {
                read && windowsHeld(expected, before, want = expected) && verified -> {
                    // Read back clean, committed, and nothing put it back: in, as after a confirm.
                    val kept = "The router kept it: a read once its watcher was due finds the schedule in uci, " +
                        "and nothing put the old firewall back."
                    scheduleOutcome = ScheduleOutcome(true, lead + kept, expected.keys)
                    revert()
                    notice = "Applied — the router kept it"
                    journal?.kept(readBack = kept, rollback = "armed $seconds s · the watcher found it kept")
                    afterApply?.invoke(true)
                    true
                }
                read && windowsHeld(expected, before, want = expected) -> {
                    // In uci, as staged, so nothing is left to apply; but no read-back passed it.
                    val unchecked = if (problems.isEmpty()) {
                        "The router kept it in uci, and nothing put the old firewall back, but the live ruleset was not " +
                            "read back, so it is not confirmed that fw4 loaded it."
                    } else {
                        "The router kept it in uci, and nothing put the old firewall back, so the rules the read-back " +
                            "found wrong above are still loaded."
                    }
                    revert()
                    failed(lead + unchecked, kept = true)
                }
                read && windowsHeld(expected, before, want = before) -> {
                    val who = if (rolledBack) "The router's watcher put the old firewall back" else "The router has the old firewall"
                    failed(lead + "$who, so nothing changed. The schedule stays staged, to apply again.", oldBack = true)
                }
                else -> {
                    val unknown = "The app cannot tell yet whether the router kept the change. The schedule stays staged; " +
                        "the next read of the firewall shows which."
                    failed(lead + unknown, unsettled = true)
                }
            }
        }

        // When the script answered: its watcher was armed before that, so it wakes within
        // `seconds` of this. Null until then, and a throw is the mark instead.
        var answered: TimeMark? = null
        return try {
            val result = session.exec(script, timeoutMs = 60_000)
            val sent = TimeSource.Monotonic.markNow()
            answered = sent
            if (!result.ok) {
                // fw4's dry run refused the batch: it was taken back out of uci, nothing was
                // committed, and no watcher was armed.
                val said = (result.stderr + "\n" + result.stdout).lines().map { it.trim() }.filter { it.isNotEmpty() }
                error = said.lastOrNull() ?: "The dry run failed (exit ${result.exitCode})."
                scheduleOutcome = ScheduleOutcome(false, said.take(8).ifEmpty { listOf("fw4 check failed (exit ${result.exitCode}).") }, expected.keys)
                journal?.failed("fw4's dry run refused the batch: ${error.orEmpty()}", exitCode = result.exitCode, rollback = "not armed: nothing was committed")
                afterApply?.invoke(false)
                return false
            }
            // The verdict needs uci as it is after the commit. A read already running may have
            // begun before it, so wait it out; a read that fails gives no verdict at all, and the
            // watcher decides.
            while (loading) delay(50)
            if (!load()) {
                val why = error?.substringAfter("Couldn't read the firewall: ") ?: "no answer"
                return settle(listOf("The firewall could not be read back after the commit ($why), so there is no verdict."), sent)
            }
            // The re-read is the verdict: uci as staged, and fw4 holding every rule of a window
            // that is on, with its hours and days. Anything else puts the old file back now.
            val back = Parsers.sections(session.exec(Commands.SCHED_READBACK, timeoutMs = 15_000).stdout)
            problems = Schedules.verify(expected, schedules, Parsers.liveSchedules(back["live"].orEmpty()), name, before)
            if (problems.isNotEmpty()) {
                val undo = session.exec(Commands.FIREWALL_ROLLBACK_NOW, timeoutMs = 30_000)
                load()
                // The drafts are still staged, to try again: ingest leaves them while applying.
                if (undo.ok && undo.stdout.lines().any { it.trim() == "rolled-back" }) {
                    return failed(problems + "The router put the old firewall back, so nothing changed.", oldBack = true)
                }
                val why = undo.stderr.lines().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: "exit ${undo.exitCode}"
                // `confirm` is gone again, so a watcher still asleep tries the copy itself when it
                // wakes. Wait for it as when nothing confirmed the batch: Apply stays held, so a
                // second one cannot meet that watcher, and the read after it says how it went.
                val stuck = "The router could not put the old firewall back ($why), so the new rules may still be loaded. " +
                    "If its watcher has not woken yet, it tries again when it does."
                return settle(problems + stuck, sent)
            }
            verified = true
            val now = Pause.parse(back["clock"].orEmpty())
            // What uci holds now for each client: the windows the batch wrote, as the verdict
            // found them, and its other windows as they are, a Firewall › Rules edit in this same
            // batch included. Whether a device is in a window, and what loaded, come from here.
            val held = expected.keys.associateWith { schedules[it] }
            val inWindow = held.filterValues { s -> s != null && Schedules.state(s.windows, s.rules, now).active }.keys.sorted()
            // The watcher claims `confirm` as it wakes, and so does this: only the first gets it.
            // No `confirmed` means the watcher was first and is putting the old file back.
            val confirm = session.exec(Commands.SCHED_CONFIRM, timeoutMs = 15_000)
            if (confirm.stdout.lines().none { it.trim() == "confirmed" }) {
                return settle(
                    listOf(
                        "The router's watcher woke before the confirm got there: the commit, the reload and the reads " +
                            "took longer than $seconds s.",
                    ),
                    sent,
                )
            }
            // As a pause does once its rule is loaded: a device in a window now loses the
            // connections it already has, which fw4 would otherwise let carry on.
            val dropped = if (inWindow.isEmpty()) emptyList() else try {
                session.exec(inWindow.joinToString("; ") { Commands.dropConnections(it) }, timeoutMs = 15_000)
                inWindow
            } catch (_: SshException) {
                // The schedule is in and confirmed; only the drop did not get there.
                emptyList()
            }
            scheduleOutcome = ScheduleOutcome(true, Schedules.appliedLines(held, dropped, name), expected.keys)
            revert()
            notice = "Applied — rollback disarmed"
            journal?.kept(readBack = "each rule loaded in fw4 with its hours and days", rollback = "armed $seconds s · disarmed")
            afterApply?.invoke(true)
            true
        } catch (e: SshException) {
            // Whether the batch got there at all is unknown; the watcher decides if it did.
            val lost = if (problems.isEmpty()) "The link dropped before the app confirmed the change: ${e.message}"
            else "The link dropped while the app put the old firewall back: ${e.message}"
            settle(problems + lost, answered ?: TimeSource.Monotonic.markNow())
        } finally {
            applying = false
        }
    }

    /**
     * Whether uci holds, for each window that [expected] changes against [before], that window as
     * [want] has it (none where [want] has none). Only those windows: the client's others may be
     * shaped elsewhere, or switched in Firewall › Rules in the same batch.
     */
    private fun windowsHeld(
        expected: Map<String, List<SchedWindow>>,
        before: Map<String, List<SchedWindow>>,
        want: Map<String, List<SchedWindow>>,
    ): Boolean = expected.all { (mac, windows) ->
        val was = before[mac].orEmpty().associateBy { it.n }
        val will = windows.associateBy { it.n }
        val target = want[mac].orEmpty().associateBy { it.n }
        val saved = savedSchedule(mac).associateBy { it.n }
        (was.keys + will.keys).filter { was[it] != will[it] }.all { n -> saved[n] == target[n] }
    }

    suspend fun checkRollback() {
        rolledBack = runCatching {
            session.exec(Commands.FIREWALL_LAST, timeoutMs = 15_000).stdout.contains("rolled-back")
        }.getOrDefault(false)
        if (rolledBack) {
            notice = "The router put the old rules back — the app could not reach it in time."
            revert()
            runCatching { load() }
        }
    }

    companion object {
        const val ROLLBACK_SECONDS = 15

        /**
         * How long past its time the watcher is given to put the old file back and reload, before
         * a read settles a schedule's Apply that nothing confirmed.
         */
        const val SETTLE_MARGIN_SECONDS = 5

        /** Added to a schedule's outcome that was left unsettled, by the read that finds the watcher's rollback. */
        const val WATCHER_PUT_IT_BACK = "The router's watcher has since put the old firewall back."

        const val SSH_PORT = 22

        val WEEKDAYS = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
        val POLICIES = listOf("ACCEPT", "REJECT", "DROP")
        val TARGETS = listOf("ACCEPT", "REJECT", "DROP")
        val PROTOCOLS = listOf("tcp" to "TCP", "udp" to "UDP", "tcp udp" to "T+U")

        /** The design's preset row. */
        val PRESETS = listOf(
            "HTTP" to 80, "HTTPS" to 443, "SSH" to 22, "WireGuard" to 51820, "Minecraft" to 25565,
        )

        /** A zone name as a uci section fragment — uci allows only word characters. */
        fun section(name: String) = name.map { if (it.isLetterOrDigit() || it == '_') it else '_' }.joinToString("")

        fun protoOverlap(a: String, b: String): Boolean {
            val x = a.split(' ').filter { it.isNotEmpty() }.toSet()
            val y = b.split(' ').filter { it.isNotEmpty() }.toSet()
            return x.isEmpty() || y.isEmpty() || (x intersect y).isNotEmpty()
        }

        fun cidrOk(text: String): Boolean {
            val parts = text.trim().split('/')
            if (parts.size > 2) return false
            if (IpMath.parse(parts[0]) == null) return false
            return parts.size == 1 || parts[1].toIntOrNull()?.let { it in 0..32 } == true
        }

        /**
         * The port ranges a DMZ covers once [except] is carved out of 1–65535.
         *
         * fw4 takes one port or one range per redirect and no negated list, so a DMZ that
         * leaves several ports alone is several redirects. The ranges are what makes "except
         * 22 and 8123" a real rule rather than a label.
         */
        fun dmzRanges(except: List<Int>): List<Pair<Int, Int>> {
            val holes = except.filter { it in 1..65535 }.distinct().sorted()
            val out = mutableListOf<Pair<Int, Int>>()
            var from = 1
            for (hole in holes) {
                if (hole > from) out += from to hole - 1
                from = hole + 1
            }
            if (from <= 65535) out += from to 65535
            return out
        }

        /**
         * The inverse: which ports a set of saved DMZ redirects leaves alone. Reading it back
         * this way means the tab shows what is on the router, not what was typed last time.
         */
        fun savedDmzExcept(dmz: List<FwForward>): List<Int> {
            if (dmz.isEmpty()) return listOf(SSH_PORT)
            val covered = dmz.mapNotNull { f ->
                // A DMZ with no port at all covers everything; the except list is then empty on
                // the router, whatever the app's own ranges beside it leave out.
                if (f.srcPort.isEmpty()) return@mapNotNull 1 to 65535
                val r = f.srcPort.split('-')
                val a = r.getOrNull(0)?.toIntOrNull() ?: return@mapNotNull null
                val b = r.getOrNull(1)?.toIntOrNull() ?: a
                a to b
            }.sortedBy { it.first }
            if (covered.isEmpty()) return emptyList()
            val holes = mutableListOf<Int>()
            var next = 1
            for ((a, b) in covered) {
                for (p in next until a) holes += p
                next = maxOf(next, b + 1)
            }
            for (p in next..65535) holes += p
            return holes.take(64)
        }
    }
}
