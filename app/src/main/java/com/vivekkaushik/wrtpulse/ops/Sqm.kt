package com.vivekkaushik.wrtpulse.ops

import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.text.UiText
import java.util.Locale
import kotlin.math.roundToLong

// Smart queue (SQM) on Internet & WAN: sqm-scripts' uci `sqm`, its `config queue` sections, and
// what tc shows on the shaped device and on its ifb.
//
// What this follows, from the openwrt-25.12 branch of openwrt/packages (sqm-scripts 1.7.2, built
// from tohojo/sqm-scripts 20ba926; its platform/openwrt files and run-openwrt.sh are the same in
// master's 1.8.0):
// - platform/openwrt/sqm-uci ships one queue, `config queue 'eth1'`: `enabled '0'`, `interface
//   'eth1'`, download 85000, upload 10000, `qdisc 'cake'`, `script 'piece_of_cake.qos'`.
// - run-openwrt.sh starts a section only when `enabled` is the number 1 (`-eq 1`), and takes
//   `interface` as the Linux device to shape: `pppoe-wan` on PPPoE, not the uci name `wan`. It
//   keeps `/var/run/sqm/<device>.state` while a queue runs. There is no daemon, so procd has no
//   instance to ask: the state file and tc are the only signs of a running queue.
// - Rates are kbit/s, and 0 leaves that direction alone (`[ "$UPLINK" -ne 0 ]`). Uploads are
//   shaped on the device itself; downloads on an ifb that the device's arriving traffic is
//   redirected to, named `ifb4` and the device, cut at 15 characters (`ifb_name`).
// - piece_of_cake.qos and layer_cake.qos run cake whatever `qdisc` says. simple.qos and
//   simplest.qos build an HTB tree with `qdisc` under it, the rate on HTB class 1:1, or cake
//   alone at the root when `qdisc` is cake.
// - A section's link layer (`linklayer`, with its `overhead` and `tcMPU`) counts only when it
//   isn't `none` (functions.sh), and `iqdisc_opts`/`eqdisc_opts` go to the qdisc as written.
//   Both describe the link the section was set up for.
// - sqm-init (`/etc/init.d/sqm`, START=50) starts every enabled queue at boot. sqm-hotplug
//   (`/etc/hotplug.d/iface/11-sqm`) restarts a device's queue on ifup, but only while the init
//   script is enabled. So a queue survives a reboot once uci has it committed and
//   `/etc/init.d/sqm enabled` holds.

/** One `config queue` section, as `uci show sqm` has it. A null option is one uci doesn't have. */
data class SqmQueue(
    /** How a uci path names it: `eth1`, or `@queue[0]` for a section with no name. */
    val section: String,
    val enabled: String? = null,
    /** `interface`: the Linux device the queue shapes. */
    val device: String? = null,
    /** kbit/s, as uci holds it. */
    val download: String? = null,
    val upload: String? = null,
    val qdisc: String? = null,
    val script: String? = null,
    /** `linklayer`: `none` (or unset), `ethernet` or `atm`. */
    val linklayer: String? = null,
    /** `iqdisc_opts` and `eqdisc_opts`: words run.sh adds to the qdisc's line, cake's `docsis` among them. */
    val iqdiscOpts: String? = null,
    val eqdiscOpts: String? = null,
) {
    /** run.sh starts a section only when `enabled` is the number 1 (`-eq 1`). Unset is off. */
    val on: Boolean get() = enabled?.trim()?.toLongOrNull() == 1L

    /**
     * The section is set up for a link of its own: a link layer other than none, or qdisc
     * options. Pointed at another device, run.sh would shape that device as this link.
     */
    val tuned: Boolean
        get() = linklayer?.trim().let { !it.isNullOrEmpty() && it != "none" } ||
            !iqdiscOpts.isNullOrBlank() || !eqdiscOpts.isNullOrBlank()
}

/** What tc shows on a device sqm names, and on the ifb its downloads go through. */
data class SqmTc(
    val device: String,
    /** `/sys/class/net/<device>` exists. */
    val present: Boolean = false,
    /** The root qdisc on the device: `cake`, `htb`, `fq_codel`, `mq`, `noqueue`…; null when tc listed none. */
    val rootKind: String? = null,
    /** The upload shaper's rate on the device in bit/s: cake's `bandwidth`, else HTB class 1:1's `rate`. */
    val shaperBits: Long? = null,
    /** `qdisc ingress ffff:` is on the device: sqm's hook that redirects arriving traffic to the ifb. */
    val ingress: Boolean = false,
    /** The ifb the device's downloads are redirected to, else the one sqm would name. */
    val ifb: String? = null,
    val ifbRootKind: String? = null,
    /** The download shaper's rate on the ifb, in bit/s. */
    val ifbShaperBits: Long? = null,
)

/** One read of [Commands.SQM_STATE]. */
data class SqmState(
    /**
     * `/etc/init.d/sqm` and `/usr/lib/sqm/run.sh` are both there. /etc/config/sqm alone proves
     * nothing: it is a conffile, and a removal leaves it behind.
     */
    val installed: Boolean = false,
    /** rc.d starts sqm at boot. The hotplug script restarts queues on ifup only while this holds. */
    val bootEnabled: Boolean = false,
    /** `/etc/hotplug.d/iface/11-sqm` is there. */
    val hotplug: Boolean = false,
    val queues: List<SqmQueue> = emptyList(),
    /** Lines `uci changes sqm` lists: written into uci by something, and not committed. */
    val uncommitted: Int = 0,
    /** Devices with a state file in /var/run/sqm: run.sh started a queue there and hasn't stopped it. */
    val running: Set<String> = emptySet(),
    /** The interfaces carrying a default route, one per device, best first ([Parsers.upstreams]). */
    val uplinks: List<Upstream> = emptyList(),
    /** Every interface netifd has: a device's uci name, and the wan zone's devices. */
    val links: List<WanLink> = emptyList(),
    /**
     * An interface's device by the device netifd built it on, where the two differ: `pppoe-wan`
     * → `eth1` on PPPoE (its dump's `l3_device` and `device`). What leaves by the first goes out
     * through the second's queue too.
     */
    val under: Map<String, Set<String>> = emptyMap(),
    /** The networks in the firewall's `wan` zone. */
    val wanZone: Set<String> = emptySet(),
    /**
     * The SoC's offload engine carries established flows: fw4's live flow table has `flags offload`
     * (on fw3, uci's `flow_offloading` and `flow_offloading_hw` are both on). Those packets never
     * reach a qdisc, so the queue shapes none of them; only what the router itself sends and
     * receives always goes through. `flow_offloading_hw` alone does nothing: fw4 builds no flow
     * table while `flow_offloading` is off, and falls back to software where the SoC can't offload.
     */
    val hwOffload: Boolean = false,
    /** tc on each device sqm names, by device. */
    val tc: Map<String, SqmTc> = emptyMap(),
    /** Cores, from /proc/cpuinfo. The speed test's CPU figure is their average. */
    val cpus: Int? = null,
)

/** The queue as the page edits it. Rates are kbit/s, as typed. */
data class SqmDraft(
    val on: Boolean,
    val device: String,
    val download: String,
    val upload: String,
    val qdisc: String,
)

/** Where a draft is written: an existing section, or a new one named [section]. */
data class SqmTarget(val section: String, val existing: SqmQueue?)

object Sqm {

    /** The package the install offer names. */
    const val PACKAGE = "sqm-scripts"

    const val CAKE = "cake"
    const val FQ_CODEL = "fq_codel"

    const val PIECE_OF_CAKE = "piece_of_cake.qos"
    const val LAYER_CAKE = "layer_cake.qos"
    const val SIMPLE = "simple.qos"
    const val SIMPLEST = "simplest.qos"

    /** The scripts that run cake whatever `qdisc` says. */
    val CAKE_SCRIPTS = setOf(PIECE_OF_CAKE, LAYER_CAKE)

    /** What the qdisc picker offers. Another qdisc an existing queue has is shown and kept. */
    val QDISCS = listOf(CAKE, FQ_CODEL)

    /** The qdiscs sqm-scripts checks for (SQM_CHECK_QDISCS): the only ones a batch line may name. */
    val KNOWN_QDISCS = setOf("cake", "fq_codel", "codel", "pie", "sfq")

    /** What a speed test's rate is cut to before it is offered: the line's rate, less headroom. */
    const val SUGGEST_SHARE = 0.9

    /**
     * A Linux device name sqm can be given and a shell line can carry: what `dev_valid_name`
     * takes, narrowed to letters, digits, dots, dashes and underscores, at most 15 characters.
     */
    private val DEVICE = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,14}$")

    fun safeDevice(name: String): Boolean = DEVICE.matches(name)

    /** kbit/s as run.sh takes it: a whole number, 0 for "don't shape". */
    private val RATE = Regex("^(0|[1-9][0-9]{0,7})$")

    /** The ifb sqm puts a device's downloads through: `ifb4` and the device, cut at 15 (`ifb_name`). */
    fun ifbName(device: String): String = "ifb4$device".take(15)

    /** The qdisc a queue really runs: the cake scripts force cake, and run.sh's default is fq_codel. */
    fun effectiveQdisc(q: SqmQueue): String = when {
        q.script?.trim() in CAKE_SCRIPTS -> CAKE
        else -> q.qdisc?.trim()?.ifEmpty { null } ?: FQ_CODEL
    }

    /**
     * The script written with a new qdisc: cake's single-tin script, else sqm's HTB one. A queue
     * that already runs the qdisc keeps its own script ([changes] writes none).
     */
    fun defaultScript(qdisc: String): String = if (qdisc == CAKE) PIECE_OF_CAKE else SIMPLE

    // ---- which uplink, which section ----

    /** The device the page offers first: the one holding the default route, v4 first, lowest metric. */
    fun defaultDevice(s: SqmState): String? = s.uplinks.firstOrNull()?.device

    /** The uci interface a device belongs to: the one routing through it, else any netifd has on it. */
    fun ifaceOf(s: SqmState, device: String): String? =
        s.uplinks.firstOrNull { it.device == device }?.name
            ?: s.links.firstOrNull { it.up && it.device == device }?.name
            ?: s.links.firstOrNull { it.device == device }?.name

    /**
     * The devices the interface picker offers: the default-route uplinks best first, the up
     * interfaces in the wan zone, and whatever a queue already names. Never the LAN.
     */
    fun devices(s: SqmState, current: String = ""): List<String> = buildList {
        s.uplinks.forEach { add(it.device) }
        s.links.filter { it.up && it.name in s.wanZone && it.device.isNotBlank() }.forEach { add(it.device) }
        s.queues.mapNotNull { it.device?.trim()?.ifEmpty { null } }.forEach { add(it) }
        if (current.isNotEmpty()) add(current)
    }.distinct().filter { safeDevice(it) }

    /**
     * The queue the page opens on: one that is on, on the best uplink that has one; else any that
     * is on; else the one Apply would write for the default-route device ([target]), none when
     * that is a new section; with no default route, the first (the shipped `eth1` stub).
     */
    fun home(s: SqmState): SqmQueue? =
        s.uplinks.firstNotNullOfOrNull { u -> s.queues.firstOrNull { it.on && it.device == u.device } }
            ?: s.queues.firstOrNull { it.on }
            ?: defaultDevice(s).let { def -> if (def != null) target(s, def).existing else s.queues.firstOrNull() }

    /**
     * Where a queue on [device] is written. The section that already names the device (the one
     * that is on, if two do); else the first that is off and not set up for a link of its own
     * ([SqmQueue.tuned]), which is the shipped `eth1` stub on a fresh install; else a new section.
     * Never a queue that is on for another device: a second WAN's queue keeps shaping its own
     * device. Nor one tuned for another link, whose link layer would frame this one.
     */
    fun target(s: SqmState, device: String): SqmTarget {
        val q = s.queues.firstOrNull { it.on && it.device == device }
            ?: s.queues.firstOrNull { it.device == device }
            ?: s.queues.firstOrNull { !it.on && !it.tuned }
        return if (q != null) SqmTarget(q.section, q) else SqmTarget(newSection(s, device), null)
    }

    /** A new section's name: the device's uci interface (`wan`), as uci names allow, numbered if taken. */
    fun newSection(s: SqmState, device: String): String {
        val taken = s.queues.map { it.section }.toSet()
        val base = (ifaceOf(s, device) ?: device).replace(Regex("[^A-Za-z0-9_]"), "_").take(32).ifEmpty { "queue" }
        return generateSequence(1) { it + 1 }.map { if (it == 1) base else "${base}_$it" }.first { it !in taken }
    }

    /** The script [want] runs once applied: its section's own while that runs the same qdisc. */
    fun scriptOf(s: SqmState, want: SqmDraft): String {
        val q = target(s, want.device).existing
        val current = q?.script?.trim()?.ifEmpty { null }
        return if (q != null && current != null && effectiveQdisc(q) == want.qdisc) current else defaultScript(want.qdisc)
    }

    /** The device exists on the router: tc's read of it, else netifd having it up. */
    fun present(s: SqmState, device: String): Boolean =
        s.tc[device]?.present ?: s.links.any { it.up && it.device == device }

    /**
     * The line under the interface picker: the device's uci interface, and whether it holds the
     * default route. With more than one, the kernel takes the lowest metric, and the line says so.
     */
    fun deviceHint(s: SqmState, device: String): List<UiText> {
        if (device.isEmpty()) return listOf(UiText.res(R.string.sqm_hint_no_route))
        val i = s.uplinks.indexOfFirst { it.device == device }
        val role = when {
            i == 0 && s.uplinks.size == 1 -> UiText.res(R.string.sqm_hint_route)
            i == 0 -> UiText.res(R.string.sqm_hint_route_lowest, s.uplinks.size)
            i > 0 -> UiText.res(R.string.sqm_hint_route_other, s.uplinks[0].device)
            else -> UiText.res(R.string.sqm_hint_route_none)
        }
        // The parts the page joins with " · ": the uci interface's name, then its role.
        return listOfNotNull(ifaceOf(s, device)?.let { UiText.verbatim(it) }, role)
    }

    /**
     * The queue as the router has it, as the page shows it before an edit. A queue that is off
     * is offered on the default-route device, which is where turning it on would put it; where
     * that takes a new section, the page starts from an empty one.
     */
    fun saved(s: SqmState): SqmDraft {
        val def = defaultDevice(s)
        val h = home(s) ?: return SqmDraft(on = false, device = def.orEmpty(), download = "", upload = "", qdisc = CAKE)
        val device = if (h.on || def == null) h.device.orEmpty() else def
        return SqmDraft(h.on, device, h.download.orEmpty(), h.upload.orEmpty(), effectiveQdisc(h))
    }

    // ---- the batch ----

    /**
     * The options to write so that uci holds [want] in its section ([target]), as option to
     * value. A new section gets them all. An existing one gets only what differs: `enabled` by
     * what run.sh reads, `qdisc` by what really runs, and `script` with a new qdisc (or where the
     * section has none, which run.sh can't start).
     */
    fun changes(s: SqmState, want: SqmDraft): List<Pair<String, String>> {
        val q = target(s, want.device).existing
        val enabled = if (want.on) "1" else "0"
        if (q == null) {
            return listOf(
                "enabled" to enabled,
                "interface" to want.device,
                "download" to want.download,
                "upload" to want.upload,
                "qdisc" to want.qdisc,
                "script" to defaultScript(want.qdisc),
            )
        }
        return buildList {
            if (q.on != want.on) add("enabled" to enabled)
            if (q.device != want.device) add("interface" to want.device)
            if (q.download != want.download) add("download" to want.download)
            if (q.upload != want.upload) add("upload" to want.upload)
            if (effectiveQdisc(q) != want.qdisc) {
                add("qdisc" to want.qdisc)
                add("script" to defaultScript(want.qdisc))
            } else if (q.script.isNullOrBlank()) {
                add("script" to defaultScript(want.qdisc))
            }
        }
    }

    /** [changes] as `uci batch` lines, a new section declared first. */
    fun ops(s: SqmState, want: SqmDraft): List<String> {
        val t = target(s, want.device)
        val c = changes(s, want)
        if (c.isEmpty()) return emptyList()
        return buildList {
            if (t.existing == null) add("set sqm.${t.section}=queue")
            c.forEach { (option, value) -> add("set sqm.${t.section}.$option='${Commands.escapeValue(value)}'") }
        }
    }

    /** An option of [q] as uci holds it; null when it doesn't. */
    fun value(q: SqmQueue, option: String): String? = when (option) {
        "enabled" -> q.enabled
        "interface" -> q.device
        "download" -> q.download
        "upload" -> q.upload
        "qdisc" -> q.qdisc
        "script" -> q.script
        else -> null
    }

    /** Why [want] can't be applied as it stands; empty when it can. */
    fun problems(want: SqmDraft): List<UiText> = problems(want, needsDevice = want.on)

    /**
     * [problems], and what [s] adds: a batch that writes `interface` needs a device even with the
     * queue off. With no default route and no section naming a device the page has none to offer,
     * and `interface ''` is no device at all.
     */
    fun problems(s: SqmState, want: SqmDraft): List<UiText> =
        problems(want, needsDevice = want.on || changes(s, want).any { it.first == "interface" })

    private fun problems(want: SqmDraft, needsDevice: Boolean): List<UiText> = buildList {
        when {
            want.device.isEmpty() -> if (needsDevice) add(UiText.res(R.string.sqm_problem_pick_device))
            !safeDevice(want.device) -> add(UiText.res(R.string.sqm_problem_bad_device, want.device))
        }
        rateProblem(R.string.sqm_problem_download_empty, R.string.sqm_problem_download_format, want.download)?.let { add(it) }
        rateProblem(R.string.sqm_problem_upload_empty, R.string.sqm_problem_upload_format, want.upload)?.let { add(it) }
        if (want.on && want.download == "0" && want.upload == "0") {
            add(UiText.res(R.string.sqm_problem_both_zero))
        }
        if (want.qdisc !in KNOWN_QDISCS) add(UiText.res(R.string.sqm_problem_bad_qdisc, want.qdisc))
    }

    private fun rateProblem(empty: Int, format: Int, value: String): UiText? = when {
        value.isEmpty() -> UiText.res(empty)
        !RATE.matches(value) -> UiText.res(format)
        else -> null
    }

    /** What a rate field keeps of what was typed: digits only, no leading zeros, at most 8. */
    fun rateInput(text: String): String {
        val digits = text.filter { it in '0'..'9' }
        if (digits.isEmpty()) return ""
        return digits.trimStart('0').ifEmpty { "0" }.take(8)
    }

    // ---- the speed test ----

    /**
     * The devices netifd shows the speed test going out by: the default route's own, and the one
     * netifd built it on (`eth1` under `pppoe-wan`). Empty with no default route.
     */
    fun testPath(s: SqmState): Set<String> {
        val d = defaultDevice(s) ?: return emptySet()
        return setOf(d) + s.under[d].orEmpty()
    }

    /**
     * A queue runs that may have shaped the speed test, which goes out by the default route: one
     * on a device of [testPath], or on a device netifd puts no interface on, such as a VLAN's
     * parent, which the test's packets may cross on their way out too. Only a queue on another
     * interface's device, a backup uplink's or the LAN's, is left out.
     */
    fun shapesTest(s: SqmState): Boolean {
        val path = testPath(s)
        val placed = s.links.map { it.device }.toSet() + s.under.values.flatten()
        return s.running.any { it in path || it !in placed }
    }

    /**
     * [SUGGEST_SHARE] of a measured rate, in kbit/s: to the nearest 100, or 10 below 1 Mbit/s, so
     * that a slow line isn't rounded to 0, which would switch shaping off. Null when nothing moved.
     */
    fun suggestKbit(mbps: Float): Long? {
        if (!(mbps > 0f) || mbps.isInfinite()) return null
        val raw = mbps * 1000.0 * SUGGEST_SHARE
        val step = if (raw >= 1000.0) 100L else 10L
        return ((raw / step).roundToLong() * step).coerceAtLeast(step)
    }

    // ---- reading back ----

    /** A rate field as Mbit/s for the eye: "84.8 Mbps", "not shaped" at 0, null when it isn't a rate. */
    fun mbpsLabel(kbit: String): UiText? {
        if (!RATE.matches(kbit)) return null
        val k = kbit.toLong()
        return when {
            k == 0L -> UiText.res(R.string.sqm_rate_unshaped)
            k >= 1_000_000L -> UiText.res(R.string.sqm_rate_gbps, String.format(Locale.ROOT, "%.2f", k / 1e6))
            else -> UiText.res(R.string.sqm_rate_mbps, String.format(Locale.ROOT, "%.1f", k / 1e3))
        }
    }

    /**
     * What tc prints for [bits], in bit/s: it divides by 1000 in whole steps while the rate stays
     * whole or is past a million, and drops the rest. 84800 kbit/s prints as `84800Kbit`, exact;
     * 1234567 kbit/s as `1234Mbit`. A read-back compares against this, not the rate written.
     */
    fun tcShown(bits: Long): Long {
        var rate = bits
        var scale = 1L
        repeat(4) {
            if (rate < 1000L || (rate % 1000L != 0L && rate < 1_000_000L)) return rate * scale
            rate /= 1000L
            scale *= 1000L
        }
        return rate * scale
    }

    /** A rate tc read back, in kbit/s as uci writes it: "16800 kbit/s", or that there is no shaper. */
    fun shaperText(bits: Long?): UiText = when {
        bits == null -> UiText.res(R.string.sqm_shaper_none)
        bits % 1000L == 0L -> UiText.res(R.string.sqm_rate_kbit, bits / 1000L)
        else -> UiText.res(R.string.sqm_rate_bit, bits)
    }

    /**
     * What uci doesn't hold yet of [want] in [section]: each option that reads otherwise, and any
     * line `uci changes sqm` still lists, since `uci show` reads that delta too and matching
     * values alone don't prove the commit.
     */
    fun uciMissing(s: SqmState, section: String, want: SqmDraft): List<UiText> = buildList {
        val q = s.queues.firstOrNull { it.section == section }
        if (q == null) {
            add(UiText.res(R.string.sqm_missing_section, "sqm.$section"))
            return@buildList
        }
        fun reads(option: String) = add(UiText.res(R.string.sqm_missing_reads, option, readBack(q, option)))
        if (q.on != want.on) reads("enabled")
        if (q.device != want.device) reads("interface")
        if (q.download != want.download) reads("download")
        if (q.upload != want.upload) reads("upload")
        if (effectiveQdisc(q) != want.qdisc) add(UiText.res(R.string.sqm_missing_qdisc, effectiveQdisc(q), want.qdisc))
        if (s.uncommitted > 0) {
            add(UiText.plural(R.plurals.sqm_missing_uncommitted, s.uncommitted))
        }
    }

    /**
     * What the router doesn't show yet of [want], applied to [section]. On: [uciMissing], rc.d
     * starting sqm at boot, run.sh's state file for the device, and tc's shaper at each rate that
     * isn't 0 (uploads on the device, downloads on its ifb, with the device's ingress hook). Off: no
     * state file and no shaper left on the ifb. Empty once it all holds.
     */
    fun missing(s: SqmState, section: String, want: SqmDraft): List<UiText> = buildList {
        addAll(uciMissing(s, section, want))
        val dev = want.device
        val tc = s.tc[dev]
        if (want.on) {
            if (!s.bootEnabled) add(UiText.res(R.string.sqm_missing_boot))
            if (dev !in s.running) {
                add(
                    if (tc != null && !tc.present) UiText.res(R.string.sqm_missing_device, dev)
                    else UiText.res(R.string.sqm_missing_state, dev)
                )
            }
            val up = want.upload.toLongOrNull() ?: 0L
            val down = want.download.toLongOrNull() ?: 0L
            if (up > 0 && tc?.shaperBits != tcShown(up * 1000L)) {
                add(UiText.res(R.string.sqm_missing_shaper, shaperText(tc?.shaperBits), dev, up))
            }
            if (down > 0) {
                val ifb = tc?.ifb ?: ifbName(dev)
                if (tc?.ifbShaperBits != tcShown(down * 1000L)) {
                    add(UiText.res(R.string.sqm_missing_shaper, shaperText(tc?.ifbShaperBits), ifb, down))
                }
                if (tc?.ingress != true) add(UiText.res(R.string.sqm_missing_ingress, dev, ifb))
            }
        } else {
            if (dev in s.running) add(UiText.res(R.string.sqm_missing_still_state, dev))
            if (tc?.ifbShaperBits != null) add(UiText.res(R.string.sqm_missing_still_shaper, shaperText(tc.ifbShaperBits), tc.ifb ?: ifbName(dev)))
        }
    }

    /** One option as a read-back line prints it: `'84800'`, or `unset`. */
    fun readBack(q: SqmQueue, option: String): UiText =
        value(q, option)?.let { UiText.verbatim("'$it'") } ?: UiText.res(R.string.sqm_value_unset)

    /** The hub row's line: "cake · ↓ 84.8 ↑ 16.8 Mbps", "off", "on in uci · not running", or not installed. */
    fun hubSummary(s: SqmState): UiText {
        if (!s.installed) return UiText.res(R.string.sqm_hub_not_installed)
        val h = home(s)
        if (h == null || !h.on) return UiText.res(R.string.sqm_hub_off)
        if (h.device.orEmpty() !in s.running) return UiText.res(R.string.sqm_hub_not_running)
        fun rate(kbit: String?): String {
            val k = kbit?.trim()?.toLongOrNull() ?: return "?"
            return if (k == 0L) "—" else String.format(Locale.ROOT, "%.1f", k / 1e3)
        }
        return UiText.res(R.string.sqm_hub_running, effectiveQdisc(h), rate(h.download), rate(h.upload))
    }
}
