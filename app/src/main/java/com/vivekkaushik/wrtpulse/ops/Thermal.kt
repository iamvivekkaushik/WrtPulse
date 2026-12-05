package com.vivekkaushik.wrtpulse.ops

/**
 * One temperature the router reports.
 *
 * [label] is what a person reads ("CPU", "Wi-Fi 5G radio"); [source] is where it came from
 * ("thermal_zone0 · cpu-thermal", "hwmon2 · mt7915_phy1"); [path] is the sysfs file read.
 */
data class TempSensor(
    val label: String,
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

    internal fun zoneLabel(type: String): String {
        val t = type.lowercase().replace('_', '-')
        return when {
            t.isEmpty() -> "Thermal zone"
            t == "x86-pkg-temp" -> "CPU package"
            t.startsWith("cpu") -> "CPU"
            t.startsWith("soc") -> "SoC"
            t.startsWith("gpu") -> "GPU"
            t.startsWith("ddr") || t.startsWith("mem") -> "Memory"
            t == "acpitz" -> "Board (ACPI)"
            t == "pch-skylake" || t.startsWith("pch") -> "Chipset"
            else -> type
        }
    }

    internal fun hwmonLabel(
        name: String,
        label: String?,
        phy: String?,
        bands: Set<String>?,
        temp: String?,
    ): String {
        if (phy != null) {
            // One band per phy is the usual case; a radio running on two at once (a single
            // wiphy driving several bands) says both rather than picking one.
            val band = bands?.takeIf { it.isNotEmpty() }?.joinToString("/")
            return if (band != null) "Wi-Fi $band radio" else "Wi-Fi radio ($phy)"
        }
        val n = name.lowercase()
        val base = when {
            n == "coretemp" -> label?.let { coretemp(it) } ?: "CPU"
            n == "k10temp" || n == "zenpower" -> label?.let { "CPU ($it)" } ?: "CPU"
            n.startsWith("nvme") -> label?.let { "NVMe drive ($it)" } ?: "NVMe drive"
            n == "drivetemp" -> "Disk"
            n.startsWith("sfp") -> "SFP module"
            n.startsWith("cpu") -> "CPU"
            n.startsWith("soc") -> "SoC"
            name.isEmpty() -> label ?: "Sensor"
            else -> label?.let { "$name ($it)" } ?: name
        }
        // Several unlabelled inputs on one chip still need telling apart.
        return if (label == null && temp != null) "$base · $temp" else base
    }

    private fun coretemp(label: String): String = when {
        label.startsWith("Package id", ignoreCase = true) -> "CPU package"
        label.startsWith("Core ", ignoreCase = true) -> "CPU core ${label.removePrefix("Core ").trim()}"
        else -> "CPU ($label)"
    }
}
