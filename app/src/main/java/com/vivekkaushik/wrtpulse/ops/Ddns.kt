package com.vivekkaushik.wrtpulse.ops

import java.util.Locale

// Dynamic DNS on Internet & WAN: ddns-scripts' uci `ddns`, its `config service` sections, and
// what its updater keeps in its run directory.
//
// What this follows, from openwrt/packages' net/ddns-scripts (2.8.2 on openwrt-24.10, 2.8.7 on
// openwrt-25.12 and master):
// - Each `config service` section is one name at one provider. `service_name` names a provider
//   file, /usr/share/ddns/default/<name>.json, holding its update URL or the script that sends
//   the update. ddns-scripts-services ships most of them, duckdns.org and dynv6.com among them;
//   Cloudflare (cloudflare.com-v4) comes with ddns-scripts-cloudflare and No-IP (no-ip.com) with
//   ddns-scripts-noip. Without `service_name`, `update_url` is the provider.
// - The updater starts a section only when `enabled` is 1. It reads the address to register
//   from netifd (`ip_source 'network'`, `ip_network '<interface>'`), asks DNS what
//   `lookup_host` resolves to now, and sends `domain`, `username` and `password` (URL-encoded)
//   in the URL, or hands them to the provider's script.
// - In its run directory (/var/run/ddns unless `ddns.global.ddns_rundir` says otherwise) it
//   keeps `<section>.pid`, `<section>.ip` (what DNS answered for lookup_host at the last check,
//   written at start and after each check interval), `<section>.update` (the router's uptime in
//   seconds when an update was last accepted; never the clock, which may not be set yet) and,
//   on 2.8.7, `<section>.nextcheck` (the uptime of the next check).
// - It sends when the address differs from what DNS answers, or when force_interval (72 hours
//   unless set) has passed since `.update`. With no `.update` it sends at once: that is how a
//   forced update is made.
// - 2.8.2 starts each section as `dynamic_dns_updater.sh -v 0 -S <section> -- start &` from
//   the init script and from /etc/hotplug.d/iface/95-ddns on ifup; the init script's boot()
//   does nothing, so the ifup hook (which runs only while `/etc/init.d/ddns enabled` holds) is
//   what starts it after a reboot. 2.8.7 makes each enabled section a procd instance, started
//   at boot and by the same hotplug hook.
// - Syslog gets notice and worse by default (`use_syslog '2'`), tagged `ddns-scripts[<pid>]`
//   with the section's name first: starts, stops, "IP update not accepted", transfer errors.
//   "Update successful" is info, so by default only the `.update` file shows a success.
// - The Cloudflare script and the URL transfer both put values into a command line the
//   updater evals inside single quotes: a `'` in a token, a username or a URL breaks out of
//   it. lookup_host and domain are cut to DNS characters before use.

/** A provider the add form offers. */
enum class DdnsProvider(
    val label: String,
    /** `service_name`: the provider file's name. Null for a custom URL, which has none. */
    val serviceName: String?,
    /** What the picker shows beside the name. */
    val site: String,
    /** The package that ships the provider file, when ddns-scripts-services doesn't. */
    val pkg: String?,
    /** What the secret field is called. */
    val secretLabel: String,
) {
    DUCKDNS("DuckDNS", "duckdns.org", "duckdns.org", null, "TOKEN"),
    CLOUDFLARE("Cloudflare", "cloudflare.com-v4", "cloudflare.com", "ddns-scripts-cloudflare", "API TOKEN"),
    NOIP("No-IP", "no-ip.com", "noip.com", "ddns-scripts-noip", "PASSWORD"),
    DYNV6("dynv6", "dynv6.com", "dynv6.com", null, "TOKEN"),
    CUSTOM("Custom URL", null, "update_url", null, "PASSWORD");

    /** The account name is the user's to type: No-IP's login; optional for a custom URL. */
    val asksUsername: Boolean get() = this == NOIP || this == CUSTOM

    companion object {
        fun of(serviceName: String?): DdnsProvider? = entries.firstOrNull { it.serviceName != null && it.serviceName == serviceName }
    }
}

/** One `config service` section, as the read has it. A null option is one uci doesn't have. */
data class DdnsService(
    /** The section's real name (`uci -X`), which is also what the updater names its files by. */
    val section: String,
    val enabled: String? = null,
    val serviceName: String? = null,
    val lookupHost: String? = null,
    val domain: String? = null,
    val username: String? = null,
    /** `password` holds something. Its value never leaves the router. */
    val passwordSet: Boolean = false,
    /** `update_url` holds something. Not read back either: a URL can carry `user:pass@`. */
    val urlSet: Boolean = false,
    val updateScript: String? = null,
    val iface: String? = null,
    val ipSource: String? = null,
    val ipNetwork: String? = null,
    val useIpv6: String? = null,
    val useHttps: String? = null,
    val cacert: String? = null,
    val checkInterval: String? = null,
    val checkUnit: String? = null,
    val forceInterval: String? = null,
    val forceUnit: String? = null,
) {
    /** The updater runs a section only when `enabled` is 1 (2.8.7's init script also takes on/true/yes). */
    val on: Boolean get() = enabled?.trim()?.lowercase(Locale.ROOT) in setOf("1", "on", "true", "yes", "enabled")

    val ipv6: Boolean get() = useIpv6?.trim() == "1"

    val provider: DdnsProvider?
        get() = DdnsProvider.of(serviceName?.trim()) ?: if (serviceName.isNullOrBlank() && urlSet) DdnsProvider.CUSTOM else null

    /** What the card calls the provider: the form's name for one it knows, else uci's. */
    val providerLabel: String
        get() = provider?.label ?: serviceName?.ifBlank { null } ?: if (updateScript != null) "custom script" else "no provider"

    /** The network the address is read from: `ip_network`, else the updater's own default. */
    val network: String
        get() = ipNetwork?.trim()?.ifEmpty { null } ?: if (ipv6) "wan6" else "wan"
}

/** What the updater keeps in its run directory for one section. */
data class DdnsRun(
    /** `.ip`: what DNS answered for lookup_host at the last check; empty when the lookup failed. */
    val registered: String? = null,
    /** `.update`: the uptime, in seconds, when an update was last accepted. */
    val updatedAt: Long? = null,
    /** `.nextcheck` (2.8.7): the uptime of the next check. */
    val nextCheck: Long? = null,
    /** `.pid`'s process, when it is still alive. */
    val pid: Long? = null,
)

/** One read of [Commands.DDNS_STATE]. */
data class DdnsState(
    /** dynamic_dns_updater.sh is there. /etc/config/ddns alone proves nothing: it outlives a removal. */
    val installed: Boolean = false,
    /** /usr/share/ddns/version: `2.8.2-74`. */
    val version: String? = null,
    /** /etc/init.d/ddns is procd's (2.8.7): one instance per enabled section. */
    val procd: Boolean = false,
    /** rc.d has ddns: the ifup hook starts sections only while this holds. */
    val bootEnabled: Boolean = false,
    /** The provider files there are, by name: `duckdns.org`, `cloudflare.com-v4`. */
    val providers: Set<String> = emptySet(),
    /** /etc/ssl/certs/ca-certificates.crt (ca-bundle) is there: HTTPS can check the provider. */
    val caBundle: Boolean = false,
    /** What can fetch a URL: curl, wget-ssl (GNU wget), uclient-fetch. */
    val fetchers: Set<String> = emptySet(),
    /** libustream-ssl is there: uclient-fetch can do HTTPS. */
    val ustreamSsl: Boolean = false,
    val services: List<DdnsService> = emptyList(),
    val runs: Map<String, DdnsRun> = emptyMap(),
    /** Lines `uci changes ddns` lists: written into uci by something, and not committed. */
    val uncommitted: Int = 0,
    /** /proc/uptime, whole seconds, read with the run files. */
    val uptime: Long? = null,
    /** The router's clock, epoch seconds. */
    val now: Long? = null,
    val links: List<WanLink> = emptyList(),
    val uplinks: List<Upstream> = emptyList(),
    /** The networks in the firewall's `wan` zone. */
    val wanZone: Set<String> = emptySet(),
    /** The last syslog lines about ddns, oldest first. */
    val log: List<String> = emptyList(),
) {
    /** Some program can fetch an HTTPS URL. */
    val https: Boolean get() = "curl" in fetchers || "wget-ssl" in fetchers || ("uclient-fetch" in fetchers && ustreamSsl)
}

/** The form's service: what Apply would leave in uci. */
data class DdnsDraft(
    val section: String,
    /** Not in uci yet: Apply declares the section. */
    val isNew: Boolean,
    /** Null for an existing section the form doesn't know how to write, which it only switches. */
    val provider: DdnsProvider?,
    val on: Boolean,
    /** The full name: `home-gw.duckdns.org`. */
    val host: String,
    /** Cloudflare's zone: `example.com`. */
    val zone: String = "",
    val username: String = "",
    /** As typed. Empty keeps the router's password, where it has one. */
    val secret: String = "",
    /** A custom URL as typed. Empty keeps the router's. */
    val url: String = "",
    /** The netifd interface whose address is registered. */
    val iface: String,
)

/** One staged change to a section. */
sealed class DdnsChange {
    abstract val section: String

    data class Upsert(val draft: DdnsDraft) : DdnsChange() {
        override val section: String get() = draft.section
    }

    data class Remove(override val section: String) : DdnsChange()
}

/** Whether DNS answers with the address the interface has now. */
enum class DdnsSync { IN_SYNC, DIFFERS, UNKNOWN }

object Ddns {

    const val PACKAGE = "ddns-scripts"
    const val CA_PACKAGE = "ca-bundle"

    /** The CA file ca-bundle installs: a file, which uclient-fetch, curl and wget all take. */
    const val CA_FILE = "/etc/ssl/certs/ca-certificates.crt"

    /** What the page may offer to install. */
    val PACKAGES: Set<String> = setOf(PACKAGE, CA_PACKAGE) + DdnsProvider.entries.mapNotNull { it.pkg }

    /** The text that stands for a password in everything the page shows. Never its length. */
    const val MASK = "••••••••"

    /** What the read prints in place of a password that is set. */
    const val SECRET_MARK = "wrtpulse-secret-set"

    /** A section name uci and the run files can both carry. */
    private val SECTION = Regex("^[A-Za-z0-9_]{1,64}$")

    fun safeSection(name: String): Boolean = SECTION.matches(name)

    /** A netifd interface name, as `ip_network` and `interface` take it. */
    fun safeIface(name: String): Boolean = SECTION.matches(name)

    private val LABEL = Regex("^[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?$")

    /** A host name with at least two labels, in the characters DNS (and the updater's filter) allow. */
    fun validHost(host: String): Boolean {
        if (host.length > 253 || !host.contains('.')) return false
        val labels = host.split('.')
        if (labels.any { !LABEL.matches(it) }) return false
        // A name ending in a number is an address, not a name.
        return labels.last().any { it.isLetter() }
    }

    /**
     * What a secret, a username or a URL may hold: printable ASCII without spaces, and without
     * the characters the updater's eval'd command lines can't carry: `'` ends the quote the
     * Cloudflare script and the URL transfer put it in, and `"`, `` ` ``, `$` and `\` are
     * refused with it so no shell ever sees one.
     */
    private const val UNSAFE = "'\"`$\\"

    fun safeText(text: String): Boolean = text.all { it in '!'..'~' && it !in UNSAFE }

    private const val SECRET_MAX = 256
    private const val USER_MAX = 128
    private const val URL_MAX = 512

    // ---- reading ----

    /** `uci -X show ddns`, allow-listed, as a map → its `service` sections, in uci's order. */
    fun services(uci: Map<String, String>): List<DdnsService> =
        uci.mapNotNull { (key, value) ->
            if (value != "service" || !key.startsWith("ddns.") || key.count { it == '.' } != 1) return@mapNotNull null
            val section = key.removePrefix("ddns.")
            fun opt(option: String): String? = uci["ddns.$section.$option"]
            DdnsService(
                section = section,
                enabled = opt("enabled"),
                serviceName = opt("service_name"),
                lookupHost = opt("lookup_host"),
                domain = opt("domain"),
                username = opt("username"),
                passwordSet = opt("password") == SECRET_MARK,
                urlSet = opt("update_url") == SECRET_MARK,
                updateScript = opt("update_script"),
                iface = opt("interface"),
                ipSource = opt("ip_source"),
                ipNetwork = opt("ip_network"),
                useIpv6 = opt("use_ipv6"),
                useHttps = opt("use_https"),
                cacert = opt("cacert"),
                checkInterval = opt("check_interval"),
                checkUnit = opt("check_unit"),
                forceInterval = opt("force_interval"),
                forceUnit = opt("force_unit"),
            )
        }

    /** The `run` section: `<section>.<kind> <value>` per file, the pid's with ` alive` when it is. */
    fun runs(text: String): Map<String, DdnsRun> {
        val out = linkedMapOf<String, DdnsRun>()
        text.lineSequence().forEach { line ->
            val name = line.substringBefore(' ').trim()
            val value = line.substringAfter(' ', "").trim()
            val section = name.substringBeforeLast('.', "")
            val kind = name.substringAfterLast('.', "")
            if (!safeSection(section)) return@forEach
            val r = out[section] ?: DdnsRun()
            out[section] = when (kind) {
                "ip" -> r.copy(registered = value.substringBefore(' ').takeIf { ip -> ip.all { it.isLetterOrDigit() || it in ".:" } }.orEmpty())
                "update" -> r.copy(updatedAt = value.toLongOrNull()?.takeIf { it > 0 })
                "nextcheck" -> r.copy(nextCheck = value.toLongOrNull()?.takeIf { it > 0 })
                "pid" -> if (value.endsWith(" alive")) r.copy(pid = value.substringBefore(' ').toLongOrNull()) else r
                else -> r
            }
        }
        return out
    }

    /** [Commands.DDNS_STATE] → the page's whole state. */
    fun state(output: String): DdnsState {
        val s = Parsers.sections(output)
        val dump = s["dump"].orEmpty().ifBlank { "{}" }
        val pkg = s["ddns"].orEmpty().trim()
        val fw = Parsers.uciShow(s["fw"].orEmpty())
        val tls = s["tls"].orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }
        return DdnsState(
            installed = pkg.startsWith("present"),
            version = pkg.removePrefix("present").trim().ifEmpty { null },
            procd = s["procd"].orEmpty().trim() == "procd",
            bootEnabled = s["boot"].orEmpty().trim() == "enabled",
            providers = s["providers"].orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }.toSet(),
            caBundle = "ca" in tls,
            fetchers = tls.filter { it in setOf("curl", "wget-ssl", "uclient-fetch") }.toSet(),
            ustreamSsl = "ustream-ssl" in tls,
            services = services(Parsers.uciShow(s["uci"].orEmpty())),
            runs = runs(s["run"].orEmpty()),
            uncommitted = s["changes"].orEmpty().trim().toIntOrNull() ?: 0,
            uptime = s["uptime"].orEmpty().trim().toLongOrNull(),
            now = s["now"].orEmpty().trim().toLongOrNull(),
            links = Parsers.wanLinks(dump),
            uplinks = Parsers.upstreams(dump),
            wanZone = Parsers.firewallZones(fw).filter { it.name == "wan" }.flatMap { it.networks }.toSet(),
            log = s["log"].orEmpty().lines().filter { it.isNotBlank() },
        )
    }

    // ---- the names other pages use ----

    /**
     * The names this router keeps registered, as a peer would dial them: each enabled service's
     * `lookup_host` (the full name; Cloudflare's `domain` is `host@zone`), IPv4 services first,
     * each once. What WireGuard's Add peer (#20) offers as the endpoint.
     */
    fun endpointHosts(services: List<DdnsService>): List<String> =
        services.filter { it.on }
            .sortedBy { if (it.ipv6) 1 else 0 }
            .mapNotNull { it.lookupHost?.trim()?.takeIf { h -> validHost(h) } }
            .distinct()

    /** [Commands.DDNS_HOSTS]' output → [endpointHosts]. It reads no secret. */
    fun endpointHosts(output: String): List<String> {
        val uci = Parsers.uciShow(output)
        val sections = uci.keys.filter { it.startsWith("ddns.") && it.endsWith(".lookup_host") }
            .map { it.removePrefix("ddns.").removeSuffix(".lookup_host") }
            .distinct()
        return endpointHosts(sections.map { sec ->
            DdnsService(
                section = sec,
                enabled = uci["ddns.$sec.enabled"],
                lookupHost = uci["ddns.$sec.lookup_host"],
                useIpv6 = uci["ddns.$sec.use_ipv6"],
            )
        })
    }

    // ---- status ----

    /** The interface's address now, as netifd has it; null when the address isn't read from one. */
    fun wanNow(s: DdnsState, svc: DdnsService): String? {
        val source = svc.ipSource?.trim()?.ifEmpty { null } ?: "network"
        if (source != "network") return null
        val link = s.links.firstOrNull { it.name == svc.network } ?: return null
        return if (svc.ipv6) link.v6Address.substringBefore('/').ifEmpty { null } else link.address.ifEmpty { null }
    }

    fun registered(s: DdnsState, svc: DdnsService): String? = s.runs[svc.section]?.registered?.ifEmpty { null }

    /** IPv6 compared by value: DNS and netifd needn't write it the same way. */
    private fun sameAddress(a: String, b: String): Boolean =
        if (a.contains(':') && b.contains(':')) expand6(a) == expand6(b) else a == b

    private fun expand6(a: String): String? {
        val parts = a.lowercase(Locale.ROOT).split("::")
        if (parts.size > 2) return null
        val head = parts[0].split(':').filter { it.isNotEmpty() }
        val tail = parts.getOrNull(1)?.split(':')?.filter { it.isNotEmpty() }.orEmpty()
        val fill = 8 - head.size - tail.size
        if (fill < 0 || (parts.size == 1 && fill != 0)) return null
        return (head + List(fill) { "0" } + tail).joinToString(":") { it.trimStart('0').ifEmpty { "0" } }
    }

    fun sync(s: DdnsState, svc: DdnsService): DdnsSync {
        val reg = registered(s, svc) ?: return DdnsSync.UNKNOWN
        val now = wanNow(s, svc) ?: return DdnsSync.UNKNOWN
        return if (sameAddress(reg, now)) DdnsSync.IN_SYNC else DdnsSync.DIFFERS
    }

    /** An interval in seconds, as the updater counts it: seconds, minutes, hours or days. */
    fun seconds(value: String?, unit: String?, defValue: Long, defUnit: String): Long {
        val v = value?.trim()?.toLongOrNull() ?: defValue
        val scale = when ((unit?.trim()?.ifEmpty { null } ?: defUnit).lowercase(Locale.ROOT)) {
            "seconds" -> 1L
            "minutes" -> 60L
            "hours" -> 3600L
            "days" -> 86_400L
            else -> 1L
        }
        return v * scale
    }

    /** The check interval, at least 300 s as the updater has it. */
    fun checkSeconds(svc: DdnsService): Long = seconds(svc.checkInterval, svc.checkUnit, 10, "minutes").coerceAtLeast(300)

    /** The force interval: 0 runs once. Never below the check interval, as the updater has it. */
    fun forceSeconds(svc: DdnsService): Long {
        val f = seconds(svc.forceInterval, svc.forceUnit, 72, "hours")
        return if (f > 0) f.coerceAtLeast(checkSeconds(svc)) else 0
    }

    /** Seconds since the last accepted update; null when there was none since the router booted. */
    fun updatedAgo(s: DdnsState, svc: DdnsService): Long? {
        val at = s.runs[svc.section]?.updatedAt ?: return null
        val up = s.uptime ?: return null
        return if (at <= up) up - at else null
    }

    /** Seconds until the updater registers again regardless; null when it won't. */
    fun registersIn(s: DdnsState, svc: DdnsService): Long? {
        val ago = updatedAgo(s, svc) ?: return null
        val force = forceSeconds(svc)
        if (force == 0L) return null
        return (force - ago).coerceAtLeast(0)
    }

    /** "45 s", "12 min", "2 h 14 min", "69 h" (hours up to four days, as the force interval reads), "6 d". */
    fun duration(seconds: Long): String {
        val s = seconds.coerceAtLeast(0)
        return when {
            s < 60 -> "$s s"
            s < 3600 -> "${s / 60} min"
            s < 10 * 3600 -> "${s / 3600} h" + (s % 3600 / 60).let { if (it > 0) " $it min" else "" }
            s < 4 * 86_400 -> "${s / 3600} h"
            else -> "${s / 86_400} d" + (s % 86_400 / 3600).let { if (it > 0) " $it h" else "" }
        }
    }

    /** The card's two dim lines. */
    fun timing(s: DdnsState, svc: DdnsService): List<String> {
        val ago = updatedAgo(s, svc)
        val first = when {
            !svc.on -> "disabled"
            ago != null -> "updated ${duration(ago)} ago"
            s.runs[svc.section]?.pid == null -> "not running"
            else -> "no update accepted since the router booted"
        }
        val via = "via ${svc.network}"
        val again = registersIn(s, svc)
        val second = when {
            !svc.on -> via
            again != null -> "registers again in ${duration(again)} · $via"
            else -> "checks every ${duration(checkSeconds(svc))} · $via"
        }
        return listOf(first, second)
    }

    /** The hub row's line. */
    fun hubSummary(s: DdnsState): String {
        if (!s.installed) return "ddns-scripts not installed"
        val on = s.services.filter { it.on }
        if (on.isEmpty()) return if (s.services.isEmpty()) "no services" else "off"
        val first = on.first()
        val name = first.lookupHost?.ifBlank { null } ?: first.section
        val more = if (on.size > 1) " +${on.size - 1}" else ""
        val state = when (sync(s, first)) {
            DdnsSync.IN_SYNC -> " · in sync"
            DdnsSync.DIFFERS -> " · differs"
            DdnsSync.UNKNOWN -> ""
        }
        return "$name$more$state"
    }

    // ---- the form ----

    /**
     * The interfaces the picker offers: the default-route uplinks best first, the wan zone's,
     * and whatever a service already names. Never the LAN.
     */
    fun ifaces(s: DdnsState, current: String = ""): List<String> = buildList {
        s.uplinks.filter { it.hasV4 }.forEach { add(it.name) }
        s.links.filter { it.name in s.wanZone && it.proto != "dhcpv6" }.forEach { add(it.name) }
        s.services.mapNotNull { it.ipNetwork?.trim()?.ifEmpty { null } }.forEach { add(it) }
        if (current.isNotEmpty()) add(current)
    }.distinct().filter { safeIface(it) }

    /** The picker's right side: `pppoe-wan · 82.44.19.7`, or what is missing. */
    fun ifaceHint(s: DdnsState, iface: String): String {
        val link = s.links.firstOrNull { it.name == iface } ?: return "not on the router"
        val addr = link.address.ifEmpty { if (link.up) "no IPv4 address" else "down" }
        return listOfNotNull(link.device.ifEmpty { null }, addr).joinToString(" · ")
    }

    /** The section a new service gets: the provider's short name, numbered when taken. */
    fun newSection(taken: Set<String>, provider: DdnsProvider): String {
        val base = when (provider) {
            DdnsProvider.DUCKDNS -> "duckdns"
            DdnsProvider.CLOUDFLARE -> "cloudflare"
            DdnsProvider.NOIP -> "noip"
            DdnsProvider.DYNV6 -> "dynv6"
            DdnsProvider.CUSTOM -> "custom"
        }
        return generateSequence(1) { it + 1 }.map { if (it == 1) base else "${base}_$it" }.first { it !in taken }
    }

    /** A new service's form: on, the default-route uplink. */
    fun blank(s: DdnsState, section: String, provider: DdnsProvider): DdnsDraft =
        DdnsDraft(section = section, isNew = true, provider = provider, on = true, host = "", iface = ifaces(s).firstOrNull() ?: "wan")

    /** An existing section as the form shows it. Nothing secret: the password field starts empty. */
    fun saved(svc: DdnsService): DdnsDraft {
        val p = svc.provider
        val host = svc.lookupHost?.trim().orEmpty()
        val zone = if (p == DdnsProvider.CLOUDFLARE) svc.domain?.substringAfter('@', "").orEmpty() else ""
        return DdnsDraft(
            section = svc.section,
            isNew = false,
            provider = p,
            on = svc.on,
            host = host,
            zone = zone,
            username = if (p?.asksUsername == true) svc.username.orEmpty() else "",
            iface = svc.network,
        )
    }

    /** The full name the form means: a bare DuckDNS subname gets `.duckdns.org`. */
    fun fullHost(d: DdnsDraft): String {
        val h = d.host.trim().lowercase(Locale.ROOT).trimEnd('.')
        return if (d.provider == DdnsProvider.DUCKDNS && h.isNotEmpty() && !h.contains('.')) "$h.duckdns.org" else h
    }

    /** The default Cloudflare zone for a host: its last two labels. */
    fun defaultZone(host: String): String = host.trim().trimEnd('.').split('.').takeLast(2).joinToString(".")

    /** `domain` as the provider reads it. */
    fun domainOf(d: DdnsDraft): String {
        val host = fullHost(d)
        return when (d.provider) {
            // DuckDNS's API takes the subname (`domains=home-gw`).
            DdnsProvider.DUCKDNS -> host.removeSuffix(".duckdns.org")
            // The Cloudflare script splits `domain` at the @: the record's name before it, the zone after.
            DdnsProvider.CLOUDFLARE -> {
                val zone = d.zone.trim().lowercase(Locale.ROOT).trimEnd('.')
                if (host == zone) "@$zone" else "${host.removeSuffix(".$zone")}@$zone"
            }
            else -> host
        }
    }

    /**
     * The options [d] wants, option to value, without the password unless one was typed and
     * without the URL unless one was typed. What a new section is written with, in order.
     */
    fun wanted(d: DdnsDraft): List<Pair<String, String>> {
        val p = d.provider ?: return listOf("enabled" to if (d.on) "1" else "0")
        val host = fullHost(d)
        val https = p != DdnsProvider.CUSTOM
        return buildList {
            add("enabled" to if (d.on) "1" else "0")
            p.serviceName?.let { add("service_name" to it) }
            if (p == DdnsProvider.CUSTOM && d.url.isNotEmpty()) add("update_url" to d.url.trim())
            add("lookup_host" to host)
            add("domain" to domainOf(d))
            when (p) {
                DdnsProvider.DUCKDNS -> add("username" to host.removeSuffix(".duckdns.org"))
                // A token, not a global key: the script sends the password as a Bearer header then.
                DdnsProvider.CLOUDFLARE -> add("username" to "Bearer")
                DdnsProvider.NOIP -> add("username" to d.username.trim())
                DdnsProvider.CUSTOM -> if (d.username.isNotBlank()) add("username" to d.username.trim())
                DdnsProvider.DYNV6 -> Unit
            }
            if (d.secret.isNotEmpty()) add("password" to d.secret)
            add("interface" to d.iface)
            add("ip_source" to "network")
            add("ip_network" to d.iface)
            if (https) {
                // No-IP's script sends user:password in a plain http:// URL unless this is set.
                add("use_https" to "1")
                add("cacert" to CA_FILE)
            }
        }
    }

    /** An option of [svc] as uci holds it; the password and URL only as set or not. */
    private fun value(svc: DdnsService, option: String): String? = when (option) {
        "enabled" -> svc.enabled
        "service_name" -> svc.serviceName
        "lookup_host" -> svc.lookupHost
        "domain" -> svc.domain
        "username" -> svc.username
        "interface" -> svc.iface
        "ip_source" -> svc.ipSource
        "ip_network" -> svc.ipNetwork
        "use_https" -> svc.useHttps
        "cacert" -> svc.cacert
        else -> null
    }

    /**
     * What [d] changes on [svc]. A new section gets everything [wanted] has. An existing one gets
     * only the options the form's edit moved: a switch writes `enabled` alone, however LuCI or a
     * hand wrote the rest (DuckDNS's `domain` as the full name, say). A typed password or URL is
     * always written; `ip_source` only when the interface moved and the address came from
     * elsewhere.
     */
    fun changes(svc: DdnsService?, d: DdnsDraft): List<Pair<String, String>> {
        val want = wanted(d)
        if (svc == null) return want
        val base = saved(svc)
        val before = wanted(base).toMap()
        return want.filter { (option, v) ->
            when (option) {
                "enabled" -> svc.on != (v == "1")
                "password", "update_url" -> true
                // A typed Cloudflare token only works with username 'Bearer'; a LuCI service set
                // up with the Global API Key holds an e-mail there, which would send the token as a key.
                "username" -> (d.provider == DdnsProvider.CLOUDFLARE && d.secret.isNotEmpty() && svc.username != v) ||
                    (before[option] != v && value(svc, option) != v)
                "ip_source" -> d.iface != base.iface && value(svc, option) != v
                else -> before[option] != v && value(svc, option) != v
            }
        }
    }

    /** The batch for every staged change, in staging order: a new section declared first. */
    fun ops(s: DdnsState, staged: Collection<DdnsChange>): List<String> = staged.flatMap { c -> ops(s, c) }

    fun ops(s: DdnsState, c: DdnsChange): List<String> = when (c) {
        is DdnsChange.Remove -> listOf("delete ddns.${c.section}")
        is DdnsChange.Upsert -> {
            val svc = s.services.firstOrNull { it.section == c.section }
            val changes = changes(svc, c.draft)
            if (changes.isEmpty()) emptyList()
            else buildList {
                if (svc == null) add("set ddns.${c.section}=service")
                changes.forEach { (option, v) -> add("set ddns.${c.section}.$option='${Commands.escapeValue(v)}'") }
            }
        }
    }

    /** [ops] as the page shows them: the password's value is [MASK]. */
    fun shown(ops: List<String>): List<String> = ops.map { mask(it) }

    private val PASSWORD_LINE = Regex("^(set ddns\\.[A-Za-z0-9_]+\\.password=).*$")

    fun mask(op: String): String = PASSWORD_LINE.replace(op) { "${it.groupValues[1]}'$MASK'" }

    /** Some staged service will be on once applied: rc.d has to start ddns for it. */
    fun turnsOn(s: DdnsState, staged: Collection<DdnsChange>): Boolean {
        val removed = staged.filterIsInstance<DdnsChange.Remove>().map { it.section }.toSet()
        val drafts = staged.filterIsInstance<DdnsChange.Upsert>().associateBy { it.section }
        return s.services.any { it.section !in removed && (drafts[it.section]?.draft?.on ?: it.on) } ||
            drafts.values.any { it.draft.isNew && it.draft.on }
    }

    /** Why [d] can't be applied as it stands; empty when it can. */
    fun problems(s: DdnsState, d: DdnsDraft): List<String> = buildList {
        if (!safeSection(d.section)) add("“${d.section}” isn't a section name uci takes.")
        val p = d.provider ?: return@buildList
        val svc = s.services.firstOrNull { it.section == d.section }
        // A switch on an existing service writes `enabled` alone; the form's checks are about
        // options it doesn't write (a LuCI apex zone, a hand-set interface) and must not stop it
        // being switched off, or back on as it was. Switched on, it still has to be able to run.
        if (svc != null && changes(svc, d).all { it.first == "enabled" }) {
            if (d.on) addAll(runChecks(s, p, https = svc.useHttps?.trim() == "1" && svc.cacert?.trim() == CA_FILE))
            return@buildList
        }
        val host = fullHost(d)
        when {
            host.isEmpty() -> add("Type the host name.")
            !validHost(host) -> add("“$host” isn't a host name: letters, digits and dashes, in dot-separated labels.")
            p == DdnsProvider.DUCKDNS && (!host.endsWith(".duckdns.org") || host.removeSuffix(".duckdns.org").contains('.')) ->
                add("A DuckDNS name is one label under duckdns.org, like home-gw.duckdns.org.")
        }
        if (p == DdnsProvider.CLOUDFLARE) {
            val zone = d.zone.trim().lowercase(Locale.ROOT).trimEnd('.')
            when {
                zone.isEmpty() -> add("Type the Cloudflare zone the name is in, like example.com.")
                !validHost(zone) -> add("“$zone” isn't a zone name.")
                validHost(host) && host != zone && !host.endsWith(".$zone") -> add("$host isn't in the zone $zone.")
            }
        }
        val label = p.secretLabel.lowercase(Locale.ROOT)
        val keeps = svc?.passwordSet == true
        when {
            d.secret.isEmpty() && !keeps && p != DdnsProvider.CUSTOM -> add("Type the $label.")
            d.secret.length > SECRET_MAX -> add("The $label is at most $SECRET_MAX characters.")
            d.secret.isNotEmpty() && !safeText(d.secret) ->
                add("The $label can't hold spaces or any of ' \" ` $ \\: ddns-scripts passes it through a shell.")
        }
        if (p == DdnsProvider.NOIP && d.username.isBlank()) add("Type the No-IP username.")
        if (d.username.isNotBlank() && (d.username.trim().length > USER_MAX || !safeText(d.username.trim()))) {
            add("The username can't hold spaces or any of ' \" ` $ \\, and is at most $USER_MAX characters.")
        }
        if (p == DdnsProvider.CUSTOM) {
            val url = d.url.trim()
            when {
                url.isEmpty() && svc?.urlSet != true -> add("Type the update URL, with [IP] where the address goes.")
                url.isEmpty() -> Unit
                url.length > URL_MAX -> add("The URL is at most $URL_MAX characters.")
                !(url.startsWith("https://") || url.startsWith("http://")) -> add("The URL starts with https:// or http://.")
                !safeText(url) -> add("The URL can't hold spaces or any of ' \" ` $ \\; percent-encode them.")
                "[IP]" !in url -> add("The URL needs [IP] where the address goes.")
                "[PASSWORD]" in url && d.secret.isEmpty() && !keeps -> add("The URL uses [PASSWORD]: type it.")
                "[USERNAME]" in url && d.username.isBlank() -> add("The URL uses [USERNAME]: type it.")
            }
        }
        when {
            d.iface.isEmpty() -> add("Pick the interface whose address is registered.")
            !safeIface(d.iface) -> add("“${d.iface}” isn't an interface name.")
        }
        addAll(runChecks(s, p, https = p != DdnsProvider.CUSTOM))
    }

    /**
     * What a service with provider [p] needs on this router to run at all: ddns-scripts, the
     * provider file, and the CA bundle when it checks the provider's certificate ([https]).
     */
    private fun runChecks(s: DdnsState, p: DdnsProvider, https: Boolean): List<String> = buildList {
        if (!s.installed) add("ddns-scripts isn't installed.")
        val needs = p.serviceName
        if (s.installed && needs != null && needs !in s.providers) {
            add("This router has no $needs provider file. Install ${p.pkg ?: "ddns-scripts-services"} first.")
        }
        if (https && !s.caBundle) add("HTTPS needs $CA_PACKAGE to check ${p.site}'s certificate. Install it first.")
    }
}
