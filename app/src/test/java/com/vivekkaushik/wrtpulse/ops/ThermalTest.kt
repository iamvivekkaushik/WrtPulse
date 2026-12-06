package com.vivekkaushik.wrtpulse.ops

import com.vivekkaushik.wrtpulse.data.Demo
import com.vivekkaushik.wrtpulse.text.en
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThermalTest {

    @Test
    fun `a filogic router reads as CPU and two radios labelled by band, hottest first`() {
        val s = Thermal.parse(Demo.tempsRaw, mapOf("phy0-ap0" to "2.4G", "phy1-ap0" to "5G"))
        assertEquals(listOf("CPU", "Wi-Fi 5G radio", "Wi-Fi 2.4G radio"), s.map { it.label.en() })
        assertEquals("thermal_zone0 · cpu-thermal", s[0].source)
        assertEquals("hwmon2 · mt7915_phy1", s[1].source)
        assertEquals("hwmon1 · mt7915_phy0", s[2].source)
        assertEquals(54.012f, s[0].celsius, 0.001f)
        assertEquals("/sys/class/hwmon/hwmon2/temp1_input", s[1].path)
    }

    @Test
    fun `the thermal zone's own hwmon mirror is not counted twice`() {
        val s = Thermal.parse(Demo.tempsRaw)
        assertEquals(3, s.size)
        assertTrue(s.none { it.source.contains("hwmon0") })
    }

    @Test
    fun `the band comes from which netdev runs on the phy, not from the phy's number`() {
        // A board where phy0 is the 5 GHz radio.
        val text = """
            /sys/class/hwmon/hwmon1/name:mt7915_phy0
            /sys/class/hwmon/hwmon1/temp1_input:60000
            /sys/class/ieee80211/phy0/hwmon1/name:mt7915_phy0
            /sys/class/net/wlan0/phy80211/name:phy0
            /sys/class/net/wlan0-1/phy80211/name:phy0
        """.trimIndent()
        val s = Thermal.parse(text, mapOf("wlan0" to "5G", "wlan0-1" to "5G"))
        assertEquals("Wi-Fi 5G radio", s.single().label.en())
    }

    @Test
    fun `a radio with nothing running on it says which phy rather than guessing a band`() {
        val text = """
            /sys/class/hwmon/hwmon1/name:mt7915_phy1
            /sys/class/hwmon/hwmon1/temp1_input:45000
            /sys/class/ieee80211/phy1/hwmon1/name:mt7915_phy1
            /sys/class/net/phy0-ap0/phy80211/name:phy0
        """.trimIndent()
        val s = Thermal.parse(text, mapOf("phy0-ap0" to "2.4G"))
        assertEquals("Wi-Fi radio (phy1)", s.single().label.en())
    }

    @Test
    fun `an mt76 chip is still a radio when the class link is missing`() {
        val text = """
            /sys/class/hwmon/hwmon3/name:mt7915_phy1
            /sys/class/hwmon/hwmon3/temp1_input:51000
            /sys/class/net/phy1-ap0/phy80211/name:phy1
        """.trimIndent()
        assertEquals("Wi-Fi 5G radio", Thermal.parse(text, mapOf("phy1-ap0" to "5G")).single().label.en())
    }

    @Test
    fun `ath10k hangs its hwmon off the PCI device behind the phy`() {
        val text = """
            /sys/class/hwmon/hwmon2/name:ath10k_hwmon
            /sys/class/hwmon/hwmon2/temp1_input:58000
            /sys/class/ieee80211/phy1/device/hwmon/hwmon2/name:ath10k_hwmon
            /sys/class/net/wlan1/phy80211/name:phy1
        """.trimIndent()
        val s = Thermal.parse(text, mapOf("wlan1" to "5G"))
        assertEquals("Wi-Fi 5G radio", s.single().label.en())
        assertEquals("hwmon2 · ath10k_hwmon", s.single().source)
    }

    @Test
    fun `a phy driving two bands at once names both`() {
        val text = """
            /sys/class/hwmon/hwmon1/name:mt7996_phy0
            /sys/class/hwmon/hwmon1/temp1_input:62000
            /sys/class/ieee80211/phy0/hwmon1/name:mt7996_phy0
            /sys/class/net/phy0.0-ap0/phy80211/name:phy0
            /sys/class/net/phy0.1-ap0/phy80211/name:phy0
        """.trimIndent()
        val s = Thermal.parse(text, mapOf("phy0.0-ap0" to "2.4G", "phy0.1-ap0" to "5G"))
        assertEquals("Wi-Fi 2.4G/5G radio", s.single().label.en())
    }

    @Test
    fun `x86 coretemp inputs are told apart by their labels`() {
        val text = """
            /sys/class/hwmon/hwmon1/name:coretemp
            /sys/class/hwmon/hwmon1/temp1_input:41000
            /sys/class/hwmon/hwmon1/temp1_label:Package id 0
            /sys/class/hwmon/hwmon1/temp2_input:39000
            /sys/class/hwmon/hwmon1/temp2_label:Core 0
            /sys/class/thermal/thermal_zone0/type:x86_pkg_temp
            /sys/class/thermal/thermal_zone0/temp:41000
        """.trimIndent()
        val s = Thermal.parse(text)
        assertEquals(setOf("CPU package", "CPU core 0"), s.filter { it.source.startsWith("hwmon") }.map { it.label.en() }.toSet())
        assertEquals("hwmon1 · coretemp · Core 0", s.first { it.label.en() == "CPU core 0" }.source)
        assertEquals("CPU package", s.first { it.source.startsWith("thermal_zone0") }.label.en())
    }

    @Test
    fun `several unlabelled inputs on one chip get their input names`() {
        val text = """
            /sys/class/hwmon/hwmon4/name:nct6775
            /sys/class/hwmon/hwmon4/temp1_input:30000
            /sys/class/hwmon/hwmon4/temp2_input:35000
        """.trimIndent()
        val s = Thermal.parse(text)
        assertEquals(listOf("nct6775 · temp2", "nct6775 · temp1"), s.map { it.label.en() })
        assertEquals("hwmon4 · nct6775 · temp2", s[0].source)
    }

    @Test
    fun `a raspberry pi's single zone reads as CPU`() {
        val text = """
            /sys/class/thermal/thermal_zone0/type:cpu-thermal
            /sys/class/thermal/thermal_zone0/temp:48686
        """.trimIndent()
        val s = Thermal.parse(text).single()
        assertEquals("CPU", s.label.en())
        assertEquals(48.686f, s.celsius, 0.001f)
    }

    @Test
    fun `unreadable, garbage and implausible values are dropped`() {
        val text = """
            /sys/class/thermal/thermal_zone0/type:cpu-thermal
            /sys/class/thermal/thermal_zone0/temp:-274000
            /sys/class/thermal/thermal_zone1/type:ddr-thermal
            /sys/class/thermal/thermal_zone1/temp:N/A
            /sys/class/thermal/thermal_zone2/type:soc-thermal
            /sys/class/thermal/thermal_zone2/temp:200000
            /sys/class/hwmon/hwmon0/name:sfp
            /sys/class/hwmon/hwmon0/temp1_input:
            grep: /sys/class/hwmon/hwmon1/temp1_input: Input/output error
            not a sensor line
        """.trimIndent()
        assertTrue(Thermal.parse(text).isEmpty())
    }

    @Test
    fun `no sensors at all is an empty list, which hides the tile`() {
        assertTrue(Thermal.parse("").isEmpty())
    }

    @Test
    fun `millidegrees convert and stay in range`() {
        assertEquals(54.5f, Thermal.celsius("54500")!!, 0.001f)
        assertEquals(-5f, Thermal.celsius("-5000")!!, 0.001f)
        assertNull(Thermal.celsius("54.5"))
        assertNull(Thermal.celsius("150000"))
        assertNull(Thermal.celsius(""))
    }

    @Test
    fun `zone types read as what they measure`() {
        assertEquals("CPU", Thermal.zoneLabel("cpu_thermal").en())
        assertEquals("SoC", Thermal.zoneLabel("soc-thermal").en())
        assertEquals("CPU package", Thermal.zoneLabel("x86_pkg_temp").en())
        assertEquals("Board (ACPI)", Thermal.zoneLabel("acpitz").en())
        assertEquals("wifi-thermal", Thermal.zoneLabel("wifi-thermal").en())
    }

    @Test
    fun `the tick reads sensors in one read-only grep and skips disk chips`() {
        val cmd = Commands.TEMPS
        assertTrue(cmd.startsWith("grep -H . "))
        assertTrue(cmd.endsWith("2>/dev/null || true"))
        assertTrue(cmd.contains("/sys/class/thermal/thermal_zone*/temp"))
        // hwmon inputs only for chips not named drivetemp: reading a disk's sensor can keep it awake.
        assertTrue(cmd.contains("[ \"\$n\" = drivetemp ] || echo \$d/temp*_input \$d/temp*_label"))
        // Nothing in it writes or chains: the only redirections are reading a name and dropping errors.
        val stripped = cmd.replace("2>/dev/null", "").replace("< \$d/name", "").replace("drivetemp ] || echo", "")
        listOf(">", "<", "|", "`", "&&", "rm ", "echo 1").forEach { bad -> assertTrue(bad, !stripped.removeSuffix("|| true").contains(bad)) }
        assertTrue(Commands.DASHBOARD_TICK.contains("echo ${Commands.SECTION} temp; $cmd"))
    }

    @Test
    fun `disk sensors are read on their own, in the same form`() {
        val cmd = Commands.DISK_TEMPS
        assertTrue(cmd.contains("[ \"\$n\" = drivetemp ] && grep -H . \$d/name \$d/temp*_input \$d/temp*_label"))
        val out = """
            /sys/class/hwmon/hwmon3/name:drivetemp
            /sys/class/hwmon/hwmon3/temp1_input:38000
        """.trimIndent()
        val disk = Thermal.parse(out).single()
        assertEquals("Disk", disk.label.en())
        assertEquals("/sys/class/hwmon/hwmon3/temp1_input", disk.path)
    }
}
