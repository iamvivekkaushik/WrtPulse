package com.vivekkaushik.wrtpulse.ops

import androidx.annotation.StringRes
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.data.WifiStore
import com.vivekkaushik.wrtpulse.text.UiText
import java.io.ByteArrayOutputStream
import java.util.Base64

/** The five record types on LuCI's Network › DNS › DNS Records tab, mapped to `/etc/config/dhcp`. */
enum class DnsRecordType(
    val uciType: String,
    @param:StringRes val chip: Int,
    @param:StringRes val group: Int,
    @param:StringRes val description: Int,
) {
    HOSTNAME("domain", R.string.dnsrec_type_hostname, R.string.dnsrec_group_hostnames, R.string.dnsrec_desc_hostname),
    CNAME("cname", R.string.dnsrec_type_cname, R.string.dnsrec_group_cname, R.string.dnsrec_desc_cname),
    MX("mxhost", R.string.dnsrec_type_mx, R.string.dnsrec_group_mx, R.string.dnsrec_desc_mx),
    SRV("srvhost", R.string.dnsrec_type_srv, R.string.dnsrec_group_srv, R.string.dnsrec_desc_srv),
    DNSRR("dnsrr", R.string.dnsrec_type_dnsrr, R.string.dnsrec_group_dnsrr, R.string.dnsrec_desc_dnsrr),
    ;

    companion object {
        fun ofUci(type: String): DnsRecordType? = entries.firstOrNull { it.uciType == type }
    }
}

/** One record from `/etc/config/dhcp`. Each type uses the subset of fields listed in [DnsRecords.optionsOf]. */
data class DnsRecord(
    val section: String,
    val type: DnsRecordType,
    val name: String = "",
    val ip: String = "",
    val target: String = "",
    val relay: String = "",
    val pref: String = "",
    val port: String = "",
    val priority: String = "",
    val weight: String = "",
    val rrnumber: String = "",
    val hexdata: String = "",
)

/** One staged new record, before it exists on the router. */
data class DnsRecordDraft(val id: Int, val record: DnsRecord)

/** One row in the DNS records list: saved, edited, staged for deletion, or new draft. */
data class DnsRecordRow(
    val key: String,
    val section: String?,
    val draftId: Int?,
    val record: DnsRecord,
    val isNew: Boolean,
    val changed: Boolean,
    val deleting: Boolean,
)

/** Decoded RFC 9460 SVCB (type 64) or HTTPS (type 65) record payload. */
data class SvcbData(val priority: Int, val target: String, val params: List<String>)

/** Everything [Commands.DNS_RECORDS_STATE] reads. */
data class DnsRecordsState(
    val records: List<DnsRecord> = emptyList(),
    val allSections: Set<String> = emptySet(),
    val localDomain: String? = null,
    val expandHosts: Boolean = false,
    val reservations: List<Reservation> = emptyList(),
    val leases: List<Lease> = emptyList(),
    val releaseVersion: String = "",
    val uncommitted: Int = 0,
) {
    /** DNS-RR (`config dnsrr`) was added in OpenWrt 24.10; older releases ignore it. */
    val dnsrrSupported: Boolean
        get() {
            val m = RELEASE_NUM.find(releaseVersion) ?: return true
            val major = m.groupValues[1].toInt()
            val minor = m.groupValues[2].toInt()
            return major > 24 || (major == 24 && minor >= 10)
        }

    companion object {
        private val RELEASE_NUM = Regex("""\b(\d+)\.(\d+)""")
    }
}

object DnsRecords {

    const val TYPE_SVCB = 64
    const val TYPE_HTTPS = 65
    const val TYPE_TXT = 16

    /** [Commands.DNS_RECORDS_STATE] → parsed state. */
    fun state(output: String): DnsRecordsState {
        val parts = Parsers.sections(output)
        val dhcp = Parsers.uciShow(parts["dhcp"].orEmpty())
        val allSections = dhcp.keys.filter { it.startsWith("dhcp.") && it.count { c -> c == '.' } == 1 }
            .map { it.removePrefix("dhcp.") }.toSet()
        val dm = allSections.firstOrNull { dhcp["dhcp.$it"] == "dnsmasq" }
        val rawDomain = dm?.let { dhcp["dhcp.$it.domain"] }?.trim()?.trim('.').orEmpty()
        val localOpt = dm?.let { dhcp["dhcp.$it.local"] }?.trim('/').orEmpty().substringBefore('/').trim('.')
        val localDomain = rawDomain.ifEmpty { localOpt }.ifEmpty { null }
        val expandHosts = dm != null && dhcp["dhcp.$dm.expandhosts"]?.trim() == "1"
        val records = allSections.mapNotNull { sec ->
            val type = DnsRecordType.ofUci(dhcp["dhcp.$sec"].orEmpty()) ?: return@mapNotNull null
            fun o(k: String) = dhcp["dhcp.$sec.$k"].orEmpty().trim()
            when (type) {
                DnsRecordType.HOSTNAME -> DnsRecord(sec, type, name = o("name"), ip = o("ip"))
                DnsRecordType.CNAME -> DnsRecord(sec, type, name = o("cname"), target = o("target"))
                DnsRecordType.MX -> DnsRecord(sec, type, name = o("domain"), relay = o("relay"), pref = o("pref"))
                DnsRecordType.SRV -> DnsRecord(
                    sec, type, name = o("srv"), target = o("target"),
                    port = o("port"), priority = o("class"), weight = o("weight"),
                )
                DnsRecordType.DNSRR -> DnsRecord(
                    sec, type, name = o("rrname"), rrnumber = o("rrnumber"),
                    hexdata = cleanHex(o("hexdata")) ?: o("hexdata"),
                )
            }
        }
        val board = runCatching { Parsers.board(parts["board"].orEmpty()) }.getOrNull()
        val version = board?.release?.removePrefix("OpenWrt")?.trim().orEmpty()
        return DnsRecordsState(
            records = records,
            allSections = allSections,
            localDomain = localDomain,
            expandHosts = expandHosts,
            reservations = Parsers.reservations(dhcp),
            leases = Parsers.leases(parts["leases"].orEmpty()),
            releaseVersion = version,
            uncommitted = parts["changes"].orEmpty().trim().toIntOrNull() ?: 0,
        )
    }

    /** Single mapping from [DnsRecord] to its UCI `(option, value)` pairs. */
    fun optionsOf(r: DnsRecord): List<Pair<String, String>> = when (r.type) {
        DnsRecordType.HOSTNAME -> listOf("name" to r.name.trim(), "ip" to r.ip.trim())
        DnsRecordType.CNAME -> listOf("cname" to r.name.trim(), "target" to r.target.trim())
        DnsRecordType.MX -> listOf("domain" to r.name.trim(), "relay" to r.relay.trim(), "pref" to r.pref.trim())
        DnsRecordType.SRV -> listOf(
            "srv" to r.name.trim(), "target" to r.target.trim(),
            "port" to r.port.trim(), "class" to r.priority.trim(), "weight" to r.weight.trim(),
        )
        DnsRecordType.DNSRR -> listOf(
            "rrname" to r.name.trim(), "rrnumber" to r.rrnumber.trim(),
            "hexdata" to (cleanHex(r.hexdata) ?: r.hexdata.trim()),
        )
    }

    /** Normalizes a DNS name for equality checks: lowercased, single trailing dot removed. */
    fun normalizeName(raw: String): String = raw.trim().lowercase().removeSuffix(".")

    /** Whether [name] is a hostname expanded with [DnsRecordsState.localDomain]. */
    fun expandsWithLocal(name: String, state: DnsRecordsState): Boolean =
        state.expandHosts && !state.localDomain.isNullOrEmpty() && name.isNotEmpty() && !name.contains('.')

    /** The FQDN a `domain` record answers for when `expandhosts` is on. */
    fun expandedName(name: String, state: DnsRecordsState): String {
        val t = name.trim()
        return if (expandsWithLocal(t, state)) "$t.${state.localDomain}" else t
    }

    /** Validates a DNS hostname (optionally with leading `_` labels for SRV, or bare `.` for SVCB target). */
    fun validHost(raw: String, allowUnderscore: Boolean = false, allowRootDot: Boolean = false): Boolean {
        val t = raw.trim()
        if (t.isEmpty()) return false
        if (allowRootDot && t == ".") return true
        val name = t.removeSuffix(".")
        if (name.isEmpty() || name.length > 253) return false
        val labels = name.split('.')
        return labels.all { label ->
            label.isNotEmpty() && label.length <= 63 &&
                !label.startsWith('-') && !label.endsWith('-') &&
                label.all { it.isAsciiLabelChar(allowUnderscore) }
        }
    }

    private fun Char.isAsciiLabelChar(allowUnderscore: Boolean): Boolean =
        this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9' || this == '-' || (allowUnderscore && this == '_')

    /** Valid IPv4 or IPv6 literal. */
    fun validIp(raw: String): Boolean {
        val t = raw.trim()
        if (t.isEmpty()) return false
        return if (t.contains(':')) DiagTarget.ipv6(t) else IpMath.valid(t)
    }

    /** Known `(fqdn, ip)` pairs from non-deleting hostname records, reservations, and active leases. */
    fun knownHosts(rows: List<DnsRecordRow>, state: DnsRecordsState): List<Pair<String, String>> {
        val out = LinkedHashMap<String, String>()
        fun add(rawName: String, ip: String) {
            val n = rawName.trim()
            if (n.isEmpty() || ip.isEmpty()) return
            val fqdn = expandedName(n, state)
            out.putIfAbsent(normalizeName(fqdn), ip)
        }
        rows.filter { !it.deleting && it.record.type == DnsRecordType.HOSTNAME }
            .forEach { add(it.record.name, it.record.ip) }
        state.reservations.forEach { add(it.name, it.ip) }
        state.leases.forEach { l -> l.hostname?.let { add(it, l.ip) } }
        return out.entries.map { it.key to it.value }
    }

    /** Devices that already answer by DHCP name without needing a DNS record. */
    fun autoNamedDevices(state: DnsRecordsState): List<String> {
        val names = LinkedHashSet<String>()
        state.reservations.forEach { if (it.name.isNotBlank()) names += expandedName(it.name, state) }
        state.leases.forEach { l -> l.hostname?.takeIf { it.isNotBlank() }?.let { names += expandedName(it, state) } }
        return names.toList()
    }

    /** Reservation or lease hostname matching [ip], for the list subtitle. */
    fun deviceNameFor(ip: String, state: DnsRecordsState): String? {
        val t = ip.trim()
        return state.reservations.firstOrNull { it.ip == t && it.name.isNotBlank() }?.name
            ?: state.leases.firstOrNull { it.ip == t && !it.hostname.isNullOrBlank() }?.hostname
    }

    /** Follows non-deleting CNAMEs (cycle-safe) to find the IP a name resolves to. */
    fun resolveTarget(name: String, rows: List<DnsRecordRow>, state: DnsRecordsState): String? {
        val known = knownHosts(rows, state).toMap()
        val cnames = rows.filter { !it.deleting && it.record.type == DnsRecordType.CNAME }
            .associate { normalizeName(it.record.name) to normalizeName(it.record.target) }
        var cur = normalizeName(name)
        val seen = mutableSetOf<String>()
        while (cur.isNotEmpty() && seen.add(cur)) {
            known[cur]?.let { return it }
            cur = cnames[cur] ?: return null
        }
        return null
    }

    /**
     * Blocking check for a CNAME alias: duplicate alias or loop makes dnsmasq exit with
     * EC_BADCONF, taking out both DNS and DHCP on the LAN.
     */
    fun aliasProblem(record: DnsRecord, key: String?, rows: List<DnsRecordRow>): UiText? {
        val alias = normalizeName(record.name)
        val target = normalizeName(record.target)
        if (!validHost(record.name)) return UiText.res(R.string.dnsrec_err_alias_invalid)
        val active = rows.filter { !it.deleting && it.key != key && it.record.type == DnsRecordType.CNAME }
        active.firstOrNull { normalizeName(it.record.name) == alias }?.let {
            return UiText.res(R.string.dnsrec_err_cname_dup, record.name.trim(), it.record.target.trim())
        }
        if (target.isEmpty()) return null
        val map = active.associate { normalizeName(it.record.name) to normalizeName(it.record.target) }
        var cur = target
        val seen = mutableSetOf<String>()
        while (cur.isNotEmpty() && seen.add(cur)) {
            if (cur == alias) return UiText.res(R.string.dnsrec_err_cname_loop, record.name.trim(), record.target.trim())
            cur = map[cur] ?: break
        }
        return null
    }

    /** Non-blocking warning when a CNAME points at a name this router doesn't know. */
    fun aliasWarning(target: String, rows: List<DnsRecordRow>, state: DnsRecordsState): UiText? {
        val t = target.trim()
        if (t.isEmpty() || !validHost(t)) return null
        if (resolveTarget(t, rows, state) != null) return null
        return UiText.res(R.string.dnsrec_warn_cname_unknown, t)
    }

    /** Single validation rule for one record, reused by the sheet and the batch review. */
    fun recordProblem(
        r: DnsRecord,
        key: String?,
        rows: List<DnsRecordRow>,
        state: DnsRecordsState,
    ): UiText? = when (r.type) {
        DnsRecordType.HOSTNAME -> when {
            !validHost(r.name) -> UiText.res(R.string.dnsrec_err_host_invalid)
            !validIp(r.ip) -> UiText.res(R.string.dnsrec_err_ip_invalid)
            else -> null
        }
        DnsRecordType.CNAME -> aliasProblem(r, key, rows)
            ?: if (!validHost(r.target)) UiText.res(R.string.dnsrec_err_target_invalid) else null
        DnsRecordType.MX -> when {
            !validHost(r.name) -> UiText.res(R.string.dnsrec_err_domain_invalid)
            !validHost(r.relay) -> UiText.res(R.string.dnsrec_err_relay_invalid)
            r.pref.isNotBlank() && r.pref.trim().toIntOrNull()?.let { it in 0..65535 } != true ->
                UiText.res(R.string.dnsrec_err_range, 0, 65535)
            else -> null
        }
        DnsRecordType.SRV -> when {
            !validHost(r.name, allowUnderscore = true) -> UiText.res(R.string.dnsrec_err_srv_invalid)
            !validHost(r.target) -> UiText.res(R.string.dnsrec_err_target_invalid)
            r.port.trim().toIntOrNull()?.let { it in 1..65535 } != true -> UiText.res(R.string.dnsrec_err_range, 1, 65535)
            r.priority.isNotBlank() && r.priority.trim().toIntOrNull()?.let { it in 0..65535 } != true ->
                UiText.res(R.string.dnsrec_err_range, 0, 65535)
            r.weight.isNotBlank() && r.weight.trim().toIntOrNull()?.let { it in 0..65535 } != true ->
                UiText.res(R.string.dnsrec_err_range, 0, 65535)
            else -> null
        }
        DnsRecordType.DNSRR -> when {
            !state.dnsrrSupported -> UiText.res(R.string.dnsrec_err_needs_2410)
            !validHost(r.name) -> UiText.res(R.string.dnsrec_err_host_invalid)
            r.rrnumber.trim().toIntOrNull()?.let { it in 1..65535 } != true -> UiText.res(R.string.dnsrec_err_range, 1, 65535)
            r.hexdata.isNotBlank() && cleanHex(r.hexdata) == null -> UiText.res(R.string.dnsrec_err_hex_invalid)
            else -> null
        }
    }

    /** `srv-host=_sip._udp.lab.lan,nas.lan,5060,10,50` — matches OpenWrt's `dnsmasq.init`. */
    fun srvPreview(r: DnsRecord): String {
        val prio = r.priority.trim()
        val weight = r.weight.trim()
        val tail = if (prio.isEmpty()) "" else ",$prio" + if (weight.isEmpty()) "" else ",$weight"
        return "srv-host=${r.name.trim()},${r.target.trim()},${r.port.trim()}$tail"
    }

    /** Short tag label for a DNS-RR type number (`HTTPS 65`, `SVCB 64`, `TXT 16`, `RR 99`). */
    fun rrTag(rrnumber: String): String = when (rrnumber.trim().toIntOrNull()) {
        TYPE_HTTPS -> "HTTPS 65"
        TYPE_SVCB -> "SVCB 64"
        TYPE_TXT -> "TXT 16"
        null -> "RR"
        else -> "RR ${rrnumber.trim()}"
    }

    /** Subtitle summary for a DNS-RR row. */
    fun rrSummary(r: DnsRecord): String {
        val num = r.rrnumber.trim().toIntOrNull()
        val hex = cleanHex(r.hexdata).orEmpty()
        if (hex.isEmpty()) return ""
        if (num == TYPE_HTTPS || num == TYPE_SVCB) {
            svcbParse(hex)?.let { d ->
                return (listOf("${d.priority}", d.target) + d.params).joinToString(" ")
            }
        }
        val bytes = hexToBytes(hex)
        return if (num == TYPE_TXT && bytes != null) bytesToRaw(bytes) else formatHex(hex)
    }

    /** Hub card summary: `7 records · 3 hostnames`, or `No records yet`. */
    fun hubSummary(state: DnsRecordsState?): UiText {
        if (state == null) return UiText.res(R.string.network_hub_reading)
        val total = state.records.size
        if (total == 0) return UiText.res(R.string.dnsrec_empty_title)
        val hosts = state.records.count { it.type == DnsRecordType.HOSTNAME }
        return if (hosts == 0) UiText.plural(R.plurals.dnsrec_hub_records, total, total)
        else UiText.res(
            R.string.common_list_dot,
            UiText.plural(R.plurals.dnsrec_hub_records, total, total),
            UiText.plural(R.plurals.dnsrec_hub_hostnames, hosts, hosts),
        )
    }

    // ---- UCI batch ----

    /** Generates a clean, collision-free UCI section name in `dhcp`. */
    fun sectionName(r: DnsRecord, taken: Set<String>): String {
        val raw = r.name.trim().lowercase()
            .map { if (it in 'a'..'z' || it in '0'..'9') it else '_' }
            .joinToString("").trim('_').replace(Regex("_+"), "_").take(24)
        return WifiStore.free(raw.ifEmpty { r.type.uciType }, taken)
    }

    /** UCI operations: edits first, then deletes (highest anonymous index first), then additions. */
    fun ops(
        state: DnsRecordsState,
        edits: Map<String, DnsRecord>,
        deletions: Collection<String>,
        drafts: List<DnsRecordDraft>,
    ): List<String> {
        val delSet = deletions.toSet()
        val editOps = edits.entries
            .filter { (sec, _) -> "dhcp.$sec" !in delSet }
            .sortedBy { it.key }
            .flatMap { (sec, staged) ->
                val saved = state.records.firstOrNull { it.section == sec } ?: return@flatMap emptyList()
                val old = optionsOf(saved).toMap()
                optionsOf(staged).mapNotNull { (k, v) ->
                    if (v == old[k].orEmpty()) null
                    else if (v.isEmpty()) "delete dhcp.$sec.$k"
                    else "set dhcp.$sec.$k='${Commands.escapeValue(v)}'"
                }
            }
        val deleteOps = Commands.uciDeleteOrder(delSet).map { "delete $it" }
        val taken = state.allSections.toMutableSet()
        val addOps = drafts.flatMap { draft ->
            val sec = sectionName(draft.record, taken).also { taken += it }
            val head = "set dhcp.$sec=${draft.record.type.uciType}"
            val opts = optionsOf(draft.record).filter { it.second.isNotEmpty() }
                .map { (k, v) -> "set dhcp.$sec.$k='${Commands.escapeValue(v)}'" }
            listOf(head) + opts
        }
        return editOps + deleteOps + addOps
    }

    /** `- old` / `+ new` lines matching [ops] in order. */
    fun diffLines(
        state: DnsRecordsState,
        edits: Map<String, DnsRecord>,
        deletions: Collection<String>,
        drafts: List<DnsRecordDraft>,
    ): List<Pair<String, Boolean>> = buildList {
        val delSet = deletions.toSet()
        edits.entries.filter { (sec, _) -> "dhcp.$sec" !in delSet }.sortedBy { it.key }.forEach { (sec, staged) ->
            val saved = state.records.firstOrNull { it.section == sec } ?: return@forEach
            val old = optionsOf(saved).toMap()
            optionsOf(staged).forEach { (k, v) ->
                val prev = old[k].orEmpty()
                if (v != prev) {
                    if (prev.isNotEmpty()) add("- dhcp.$sec.$k='$prev'" to false)
                    if (v.isNotEmpty()) add("+ dhcp.$sec.$k='$v'" to true)
                }
            }
        }
        Commands.uciDeleteOrder(delSet).forEach { path ->
            val sec = path.removePrefix("dhcp.")
            val r = state.records.firstOrNull { it.section == sec }
            val note = r?.let { "  ${it.name}, ${it.type.uciType}" }.orEmpty()
            add("- $path$note" to false)
        }
        val taken = state.allSections.toMutableSet()
        drafts.forEach { draft ->
            val sec = sectionName(draft.record, taken).also { taken += it }
            add("+ dhcp.$sec=${draft.record.type.uciType}" to true)
            optionsOf(draft.record).filter { it.second.isNotEmpty() }
                .forEach { (k, v) -> add("+ dhcp.$sec.$k='$v'" to true) }
        }
    }

    /** True once a re-read matches the applied edits, deletions, and additions. */
    fun matchesAfter(
        after: DnsRecordsState,
        edits: Map<String, DnsRecord>,
        deletions: Collection<String>,
        drafts: List<DnsRecordDraft>,
    ): Boolean {
        val bySec = after.records.associateBy { it.section }
        if (deletions.any { it.removePrefix("dhcp.") in bySec }) return false
        for ((sec, want) in edits) {
            if ("dhcp.$sec" in deletions) continue
            val got = bySec[sec] ?: return false
            if (optionsOf(got) != optionsOf(want)) return false
        }
        return drafts.all { d ->
            val want = optionsOf(d.record)
            after.records.any { it.type == d.record.type && optionsOf(it) == want }
        }
    }

    // ---- hex / raw / RFC 9460 SVCB codec ----

    private val HEX_CLEAN = Regex("^[0-9a-fA-F]*$")

    /** Strips spaces and colons, returns lowercase contiguous hex, or null if malformed. */
    fun cleanHex(raw: String): String? {
        val s = raw.replace(" ", "").replace(":", "").lowercase()
        return if (s.length % 2 == 0 && HEX_CLEAN.matches(s)) s else null
    }

    /** `0b763d` → `0b 76 3d`. */
    fun formatHex(hex: String): String =
        (cleanHex(hex) ?: hex).chunked(2).joinToString(" ")

    fun hexToBytes(hex: String): ByteArray? {
        val c = cleanHex(hex) ?: return null
        return ByteArray(c.length / 2) { i -> c.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }

    fun bytesToHex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    /** Printable ASCII as-is, non-printable bytes (like TXT length bytes) as `·`. */
    fun bytesToRaw(bytes: ByteArray): String =
        bytes.map { b ->
            val v = b.toInt() and 0xFF
            if (v in 0x20..0x7E) v.toChar() else '·'
        }.joinToString("")

    /** Encodes raw text to contiguous hex. For TXT (16), prefixes <=255-byte length chunks. */
    fun rawToHex(raw: String, isTxt: Boolean): String {
        if (raw.isEmpty()) return ""
        val text = if (isTxt) raw.removePrefix("·") else raw
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (!isTxt) return bytesToHex(bytes)
        val out = ByteArrayOutputStream()
        var pos = 0
        while (pos < bytes.size) {
            val len = minOf(255, bytes.size - pos)
            out.write(len)
            out.write(bytes, pos, len)
            pos += len
        }
        return bytesToHex(out.toByteArray())
    }

    private val PARAM_KEYS = mapOf(
        "mandatory" to 0,
        "alpn" to 1,
        "no-default-alpn" to 2,
        "port" to 3,
        "ipv4hint" to 4,
        "ech" to 5,
        "ipv6hint" to 6,
    )
    private val PARAM_NAMES = PARAM_KEYS.entries.associate { (k, v) -> v to k }

    /** Encodes priority, target, and `key=value` lines into RFC 9460 SVCB/HTTPS wire hex. */
    fun svcbBuild(priorityText: String, targetText: String, paramsText: String): Result<String> {
        val prio = priorityText.trim().toIntOrNull()
        if (prio == null || prio !in 0..65535) return Result.failure(IllegalArgumentException("priority"))
        val target = targetText.trim().ifEmpty { "." }
        val targetBytes = encodeDnsName(target) ?: return Result.failure(IllegalArgumentException("target"))
        val params = sortedMapOf<Int, ByteArray>()
        for (rawLine in paramsText.lines()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val eq = line.indexOf('=')
            val keyName = (if (eq < 0) line else line.substring(0, eq)).trim().lowercase()
            val value = if (eq < 0) "" else line.substring(eq + 1).trim()
            val keyNum = PARAM_KEYS[keyName]
                ?: keyName.takeIf { it.startsWith("key") }?.removePrefix("key")?.toIntOrNull()?.takeIf { it in 0..65535 }
                ?: return Result.failure(IllegalArgumentException("param:$keyName"))
            if (keyNum in params) return Result.failure(IllegalArgumentException("dup:$keyName"))
            val valBytes = encodeSvcbParam(keyNum, value)
                ?: return Result.failure(IllegalArgumentException("value:$keyName"))
            params[keyNum] = valBytes
        }
        val out = ByteArrayOutputStream()
        out.writeUint16(prio)
        out.write(targetBytes)
        params.forEach { (k, v) ->
            out.writeUint16(k)
            out.writeUint16(v.size)
            out.write(v)
        }
        return Result.success(bytesToHex(out.toByteArray()))
    }

    private fun encodeSvcbParam(key: Int, value: String): ByteArray? {
        return when (key) {
        0 -> { // mandatory
            val list = value.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
            if (list.isEmpty()) return null
            val nums = list.map { name ->
                PARAM_KEYS[name] ?: name.removePrefix("key").toIntOrNull()?.takeIf { it in 0..65535 } ?: return null
            }.distinct().sorted()
            ByteArrayOutputStream().apply { nums.forEach { writeUint16(it) } }.toByteArray()
        }
        1 -> { // alpn
            val list = value.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            if (list.isEmpty()) return null
            ByteArrayOutputStream().apply {
                for (id in list) {
                    val b = id.toByteArray(Charsets.UTF_8)
                    if (b.size !in 1..255) return null
                    write(b.size); write(b)
                }
            }.toByteArray()
        }
        2 -> if (value.isEmpty()) ByteArray(0) else null // no-default-alpn
        3 -> { // port
            val p = value.toIntOrNull() ?: return null
            if (p !in 0..65535) return null
            ByteArrayOutputStream().apply { writeUint16(p) }.toByteArray()
        }
        4 -> { // ipv4hint
            val ips = value.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            if (ips.isEmpty()) return null
            ByteArrayOutputStream().apply {
                for (ip in ips) {
                    val v = IpMath.parse(ip) ?: return null
                    write(((v shr 24) and 0xFF).toInt())
                    write(((v shr 16) and 0xFF).toInt())
                    write(((v shr 8) and 0xFF).toInt())
                    write((v and 0xFF).toInt())
                }
            }.toByteArray()
        }
        5 -> runCatching { Base64.getDecoder().decode(value) }.getOrNull() // ech
        6 -> { // ipv6hint
            val ips = value.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            if (ips.isEmpty()) return null
            ByteArrayOutputStream().apply {
                for (ip in ips) {
                    val b = ipv6Bytes(ip) ?: return null
                    write(b)
                }
            }.toByteArray()
        }
        else -> if (value.isEmpty()) ByteArray(0) else hexToBytes(value)
        }
    }

    /** Decodes RFC 9460 SVCB/HTTPS wire hex, or returns null when malformed. */
    fun svcbParse(hex: String): SvcbData? {
        val bytes = hexToBytes(hex) ?: return null
        if (bytes.size < 3) return null
        val prio = ((bytes[0].toInt() and 0xFF) shl 8) or (bytes[1].toInt() and 0xFF)
        val (target, next) = decodeDnsName(bytes, 2) ?: return null
        val params = mutableListOf<String>()
        var i = next
        while (i < bytes.size) {
            if (i + 4 > bytes.size) return null
            val key = ((bytes[i].toInt() and 0xFF) shl 8) or (bytes[i + 1].toInt() and 0xFF)
            val len = ((bytes[i + 2].toInt() and 0xFF) shl 8) or (bytes[i + 3].toInt() and 0xFF)
            i += 4
            if (i + len > bytes.size) return null
            val slice = bytes.copyOfRange(i, i + len)
            i += len
            params += decodeSvcbParam(key, slice)
        }
        return SvcbData(prio, target, params)
    }

    private fun decodeSvcbParam(key: Int, value: ByteArray): String {
        val name = PARAM_NAMES[key] ?: "key$key"
        return when (key) {
            0 -> {
                val keys = (value.indices step 2).mapNotNull { j ->
                    if (j + 1 >= value.size) null
                    else {
                        val k = ((value[j].toInt() and 0xFF) shl 8) or (value[j + 1].toInt() and 0xFF)
                        PARAM_NAMES[k] ?: "key$k"
                    }
                }
                "$name=${keys.joinToString(",")}"
            }
            1 -> {
                val ids = mutableListOf<String>()
                var j = 0
                while (j < value.size) {
                    val l = value[j].toInt() and 0xFF
                    if (j + 1 + l > value.size) break
                    ids += String(value, j + 1, l, Charsets.UTF_8)
                    j += 1 + l
                }
                "$name=${ids.joinToString(",")}"
            }
            2 -> name
            3 -> if (value.size == 2) "$name=${((value[0].toInt() and 0xFF) shl 8) or (value[1].toInt() and 0xFF)}" else "$name=${bytesToHex(value)}"
            4 -> if (value.size % 4 == 0) {
                val ips = (value.indices step 4).map { j ->
                    (0..3).joinToString(".") { (value[j + it].toInt() and 0xFF).toString() }
                }
                "$name=${ips.joinToString(",")}"
            } else "$name=${bytesToHex(value)}"
            5 -> "$name=${Base64.getEncoder().encodeToString(value)}"
            6 -> if (value.size % 16 == 0) {
                val ips = (value.indices step 16).map { j ->
                    (0 until 16 step 2).joinToString(":") { off ->
                        val w = ((value[j + off].toInt() and 0xFF) shl 8) or (value[j + off + 1].toInt() and 0xFF)
                        w.toString(16)
                    }
                }
                "$name=${ips.joinToString(",")}"
            } else "$name=${bytesToHex(value)}"
            else -> if (value.isEmpty()) name else "$name=${bytesToHex(value)}"
        }
    }

    private fun ByteArrayOutputStream.writeUint16(v: Int) {
        write((v shr 8) and 0xFF)
        write(v and 0xFF)
    }

    /** Encodes a domain name into DNS wire format labels; `.` encodes as a single zero byte. */
    fun encodeDnsName(raw: String): ByteArray? {
        val t = raw.trim()
        if (t == ".") return byteArrayOf(0)
        if (!validHost(t)) return null
        val out = ByteArrayOutputStream()
        t.removeSuffix(".").split('.').forEach { label ->
            val b = label.toByteArray(Charsets.UTF_8)
            if (b.size !in 1..63) return null
            out.write(b.size)
            out.write(b)
        }
        out.write(0)
        return out.toByteArray()
    }

    /** Decodes DNS wire format labels at [offset] → `(dottedName, nextOffset)`. */
    fun decodeDnsName(bytes: ByteArray, offset: Int): Pair<String, Int>? {
        val labels = mutableListOf<String>()
        var i = offset
        while (i < bytes.size) {
            val len = bytes[i].toInt() and 0xFF
            i++
            if (len == 0) return (if (labels.isEmpty()) "." else labels.joinToString(".")) to i
            if (len > 63 || i + len > bytes.size) return null
            labels += String(bytes, i, len, Charsets.UTF_8)
            i += len
        }
        return null
    }

    /** Pure-Kotlin IPv6 literal → 16 bytes (zero DNS lookups). */
    fun ipv6Bytes(text: String): ByteArray? {
        val t = text.trim()
        if (!DiagTarget.ipv6(t)) return null
        val gap = t.indexOf("::")
        val head = if (gap >= 0) t.substring(0, gap) else t
        val tail = if (gap >= 0) t.substring(gap + 2) else ""
        fun parsePart(part: String): List<Int>? {
            if (part.isEmpty()) return emptyList()
            val out = mutableListOf<Int>()
            for (g in part.split(':')) {
                if (g.contains('.')) {
                    val v = IpMath.parse(g) ?: return null
                    out += ((v shr 16) and 0xFFFF).toInt()
                    out += (v and 0xFFFF).toInt()
                } else {
                    out += g.toInt(16)
                }
            }
            return out
        }
        val h = parsePart(head) ?: return null
        val tl = parsePart(tail) ?: return null
        val fill = if (gap >= 0) 8 - h.size - tl.size else 0
        if (fill < 0 || h.size + fill + tl.size != 8) return null
        val words = h + List(fill) { 0 } + tl
        return ByteArray(16).apply {
            words.forEachIndexed { idx, w ->
                this[idx * 2] = ((w shr 8) and 0xFF).toByte()
                this[idx * 2 + 1] = (w and 0xFF).toByte()
            }
        }
    }
}
