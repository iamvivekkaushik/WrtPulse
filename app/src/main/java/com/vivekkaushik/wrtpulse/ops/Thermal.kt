package com.vivekkaushik.wrtpulse.ops

import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.text.UiText

/**
 * One temperature the router reports.
 *
 * [label] is what a person reads ("CPU", "Wi-Fi 5G radio"); [source] is where it came from
 * ("thermal_zone0 · cpu-thermal", "hwmon2 · mt7915_phy1"); [path] is the sysfs file read.
 */
data class TempSensor(
    val label: UiText,
    val source: String,
    val path: String,
    val celsius: Float,
)

/**
 * The router's temperature sensors, from the `temp` section of the dashboard tick.
 *
 * That section is one `grep -H .` over sysfs (see [Commands.TEMPS]), so every line is
 * `path:value`. sysfs paths never hold a colon, so the first one splits them.
 */
object Thermal {

    /** Anything outside this is a sensor that is off or broken, not a temperature. */
    private const val MIN_C = -40f
    private const val MAX_C = 150f

    private val ZONE_TEMP = Regex("""^/sys/class/thermal/(thermal_zone\d+)/temp$""")
    private val ZONE_TYPE = Regex("""^/sys/class/thermal/(thermal_zone\d+)/type$""")
    // The thermal core mirrors each zone as an hwmon device under the zone itself.
    private val ZONE_MIRROR = Regex("""^/sys/class/thermal/thermal_zone\d+/(hwmon\d+)/name$""")
    private val HWMON_NAME = Regex("""^/sys/class/hwmon/(hwmon\d+)/name$""")
    private val HWMON_INPUT = Regex("""^/sys/class/hwmon/(hwmon\d+)/(temp\d+)_input$""")
    private val HWMON_LABEL = Regex("""^/sys/class/hwmon/(hwmon\d+)/(temp\d+)_label$""")
    // mt76 hangs its hwmon off the wiphy (phyN/hwmonM); ath10k/ath11k off the PCI device
    // behind it (phyN/device/hwmon/hwmonM).
    private val PHY_HWMON = Regex("""^/sys/class/ieee80211/(phy\d+)/(?:device/hwmon/)?(hwmon\d+)/name$""")
    private val PHY_IN_NAME = Regex("""_(phy\d+)$""")
    private val NET_PHY = Regex("""^/sys/class/net/([^/]+)/phy80211/name$""")

    /**
     * Parses the `temp` section.
     *
     * [ifaceBands] maps a wireless netdev to its band ("5G"), from netifd's wireless status in
     * the same tick; the section itself maps each netdev to its phy. Together they tell which
     * band a radio's sensor belongs to. A radio with no interface up gets no band: guessing
     * from phy numbers (phy0 = 2.4 GHz) is wrong on plenty of boards.
     *
     * Hottest first.
     */
    fun parse(text: String, ifaceBands: Map<String, String> = emptyMap()): List<TempSensor> {
        val zoneTemps = LinkedHashMap<String, Pair<String, String>>() // zone → (path, value)
        val zoneTypes = HashMap<String, String>()
        val mirrors = HashSet<String>()
        val hwmonNames = HashMap<String, String>()
        val inputs = LinkedHashMap<Pair<String, String>, Pair<String, String>>() // (hwmon, tempN) → (path, value)
        val labels = HashMap<Pair<String, String>, String>()
        val hwmonPhy = HashMap<String, String>()
        val phyBands = HashMap<String, MutableSet<String>>()

        text.lineSequence().forEach { raw ->
            val line = raw.trimEnd('\r')
            val colon = line.indexOf(':')
            if (colon <= 0) return@forEach
            val path = line.substring(0, colon)
            val value = line.substring(colon + 1).trim()
            ZONE_TEMP.matchEntire(path)?.let { zoneTemps[it.groupValues[1]] = path to value; return@forEach }
            ZONE_TYPE.matchEntire(path)?.let { zoneTypes[it.groupValues[1]] = value; return@forEach }
            ZONE_MIRROR.matchEntire(path)?.let { mirrors += it.groupValues[1]; return@forEach }
            HWMON_NAME.matchEntire(path)?.let { hwmonNames[it.groupValues[1]] = value; return@forEach }
            HWMON_INPUT.matchEntire(path)?.let {
                inputs[it.groupValues[1] to it.groupValues[2]] = path to value; return@forEach
            }
            HWMON_LABEL.matchEntire(path)?.let {
                labels[it.groupValues[1] to it.groupValues[2]] = value; return@forEach
            }
            PHY_HWMON.matchEntire(path)?.let { hwmonPhy[it.groupValues[2]] = it.groupValues[1]; return@forEach }
            NET_PHY.matchEntire(path)?.let { m ->
                ifaceBands[m.groupValues[1]]?.takeIf { it != "?" }?.let { band ->
                    phyBands.getOrPut(value) { linkedSetOf() } += band
                }
            }
        }

        val out = mutableListOf<TempSensor>()
        zoneTemps.forEach { (zone, pv) ->
            val c = celsius(pv.second) ?: return@forEach
            val type = zoneTypes[zone].orEmpty()
            out += TempSensor(
                label = zoneLabel(type),
                source = if (type.isEmpty()) zone else "$zone · $type",
                path = pv.first,
                celsius = c,
            )
        }
        val perHwmon = inputs.keys.groupingBy { it.first }.eachCount()
        inputs.forEach { (key, pv) ->
            val (hwmon, temp) = key
            if (hwmon in mirrors) return@forEach
            val c = celsius(pv.second) ?: return@forEach
            val name = hwmonNames[hwmon].orEmpty()
            val label = labels[key]
            // mt76 names its chip after the phy too; that covers a kernel where the class
            // link the section reads isn't there.
            val phy = hwmonPhy[hwmon] ?: PHY_IN_NAME.find(name)?.groupValues?.get(1)
            val several = (perHwmon[hwmon] ?: 0) > 1
            out += TempSensor(
                label = hwmonLabel(name, label, phy, phy?.let { phyBands[it] }, temp.takeIf { several }),
                source = listOfNotNull(hwmon, name.ifEmpty { null }, (label ?: temp).takeIf { several || label != null })
                    .joinToString(" · "),
                path = pv.first,
                celsius = c,
            )
        }
        return out.sortedByDescending { it.celsius }
    }

    /** sysfs reports millidegrees Celsius. A value that isn't a plain integer is not read. */
    internal fun celsius(raw: String): Float? {
        val milli = raw.trim().toLongOrNull() ?: return null
        val c = milli / 1000f
        return c.takeIf { it > MIN_C && it < MAX_C }
    }

    /** A thermal zone's type as a person reads it; an unknown type is shown as the kernel names it. */
    internal fun zoneLabel(type: String): UiText {
        val t = type.lowercase().replace('_', '-')
        return when {
            t.isEmpty() -> UiText.res(R.string.thermal_zone)
            t == "x86-pkg-temp" -> UiText.res(R.string.thermal_cpu_package)
            t.startsWith("cpu") -> UiText.res(R.string.thermal_cpu)
            t.startsWith("soc") -> UiText.res(R.string.thermal_soc)
            t.startsWith("gpu") -> UiText.res(R.string.thermal_gpu)
            t.startsWith("ddr") || t.startsWith("mem") -> UiText.res(R.string.thermal_memory)
            t == "acpitz" -> UiText.res(R.string.thermal_board_acpi)
            t == "pch-skylake" || t.startsWith("pch") -> UiText.res(R.string.thermal_chipset)
            else -> UiText.verbatim(type)
        }
    }

    internal fun hwmonLabel(
        name: String,
        label: String?,
        phy: String?,
        bands: Set<String>?,
        temp: String?,
    ): UiText {
        if (phy != null) {
            // One band per phy is the usual case; a radio running on two at once (a single
            // wiphy driving several bands) says both rather than picking one.
            val band = bands?.takeIf { it.isNotEmpty() }?.joinToString("/")
            return if (band != null) UiText.res(R.string.thermal_wifi_band, band) else UiText.res(R.string.thermal_wifi_phy, phy)
        }
        val n = name.lowercase()
        // A chip's or input's own name (nct6775, temp2, "Tctl") is shown as the kernel gives it.
        val base = when {
            n == "coretemp" -> label?.let { coretemp(it) } ?: UiText.res(R.string.thermal_cpu)
            n == "k10temp" || n == "zenpower" -> label?.let { UiText.res(R.string.thermal_cpu_named, it) } ?: UiText.res(R.string.thermal_cpu)
            n.startsWith("nvme") -> label?.let { UiText.res(R.string.thermal_nvme_named, it) } ?: UiText.res(R.string.thermal_nvme)
            n == "drivetemp" -> UiText.res(R.string.thermal_disk)
            n.startsWith("sfp") -> UiText.res(R.string.thermal_sfp)
            n.startsWith("cpu") -> UiText.res(R.string.thermal_cpu)
            n.startsWith("soc") -> UiText.res(R.string.thermal_soc)
            name.isEmpty() -> label?.let { UiText.verbatim(it) } ?: UiText.res(R.string.thermal_sensor)
            else -> UiText.verbatim(label?.let { "$name ($it)" } ?: name)
        }
        // Several unlabelled inputs on one chip still need telling apart.
        return if (label == null && temp != null) UiText.res(R.string.common_list_dot, base, temp) else base
    }

    private fun coretemp(label: String): UiText = when {
        label.startsWith("Package id", ignoreCase = true) -> UiText.res(R.string.thermal_cpu_package)
        label.startsWith("Core ", ignoreCase = true) -> UiText.res(R.string.thermal_cpu_core, label.removePrefix("Core ").trim())
        else -> UiText.res(R.string.thermal_cpu_named, label)
    }
}
