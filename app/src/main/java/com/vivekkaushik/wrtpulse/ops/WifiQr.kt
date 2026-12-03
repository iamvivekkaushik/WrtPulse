package com.vivekkaushik.wrtpulse.ops

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.io.File

/**
 * One network as a Wi-Fi QR code carries it: everything a phone camera needs to join, and
 * nothing it does not.
 */
data class WifiCode(
    val ssid: String,
    /** The passphrase or WEP key exactly as a phone has to use it; empty on an open network. */
    val key: String,
    /** The `T:` field: [WifiQr.WPA], [WifiQr.WEP] or [WifiQr.OPEN]. */
    val type: String,
    /** `R:1`, WPA3-Personal only: a phone that knows WPA3 must not try WPA2 on it. */
    val wpa3Only: Boolean = false,
    /** `H:true`: the phone has to probe for the name, since the router does not beacon it. */
    val hidden: Boolean = false,
    /** The security as the sheet's tag reads: "WPA2", "WPA2/WPA3", "WPA3", "WEP", "OPEN"… */
    val label: String,
) {
    val open: Boolean get() = type == WifiQr.OPEN

    /** The `WIFI:` string inside the code. It carries the password: never log it. */
    val payload: String get() = WifiQr.payload(this)
}

/** Either a code a phone camera can join from, or the one line saying why there is none. */
sealed interface WifiQrPlan {
    data class Code(val code: WifiCode) : WifiQrPlan
    data class NoCode(val reason: String) : WifiQrPlan
}

/** A network on the share sheet: its code, or why it has none, and where it is on the air. */
data class WifiShare(
    val ssid: String,
    val plan: WifiQrPlan,
    /** At least one of its APs is broadcasting, as the router has it saved. */
    val onAir: Boolean,
    /**
     * "5G", "2.4G" — the bands it is on the air on; when it is on none, every band it is
     * saved on.
     */
    val bands: List<String>,
    /**
     * Staged edits to it that are not applied yet. The code is for the network the router
     * runs now, so the sheet says the edits are not in it.
     */
    val pendingChanges: Boolean = false,
) {
    val code: WifiCode? get() = (plan as? WifiQrPlan.Code)?.code

    companion object {
        /**
         * [net] on the share sheet, given its [copies] ([WifiQr.copies]) and the router's
         * [radios]. A copy is on the air when it and its radio are both switched on, as the
         * router has them saved. Only the bands of the copies on the air are listed, so a
         * band whose copy is off never sits beside "on the air"; with none on the air, every
         * copy's band is.
         */
        fun of(net: WifiNetwork, copies: List<WifiNetwork>, radios: List<WifiRadio>, pendingChanges: Boolean = false): WifiShare {
            fun radio(device: String) = radios.firstOrNull { it.section == device }
            val live = copies.filter { !it.disabled && radio(it.device)?.disabled != true }
            return WifiShare(
                ssid = net.ssid,
                plan = WifiQr.plan(net),
                onAir = live.isNotEmpty(),
                bands = live.ifEmpty { copies }.mapNotNull { radio(it.device)?.band }.distinct(),
                pendingChanges = pendingChanges,
            )
        }
    }
}

/**
 * The Wi-Fi QR format: `WIFI:T:WPA;S:<ssid>;P:<password>;;`, which every phone camera reads.
 *
 * Two documents describe it. ZXing's "Barcode Contents" page started it and gives the escaping:
 * `\ ; , : "` each take a backslash. The Wi-Fi Alliance's WPA3 specification (section 7, since
 * v3.0) made it a standard and added the WPA3 fields. Where they differ, this follows what the
 * phones that scan it actually do, which is the Alliance's reading:
 *
 * - **WPA3 is `T:WPA`, not `T:SAE`.** The specification has one type for every password
 *   network, WPA2 and WPA3 alike, and marks a WPA3-only one with the transition-disable field
 *   `R:1`. `T:SAE` is Android's own invention. Android reads it, but the iPhone camera does not
 *   (its scanner is reported to know only nopass, WEP, WPA, WPA2 and WPA/WPA2), some Android
 *   cameras call it "not supported", and ZXing's Android app rejects it; KDE moved its share
 *   codes from `T:SAE` to `T:WPA` in 2026 for the same reason. Android 15's own parser turns
 *   `T:WPA;R:1` into a WPA3-only profile; Android 12 to 14 ignore `R:` and join anyway, through
 *   the WPA3 auto-upgrade they add to every WPA2 profile. Every parser that does not know `R:`
 *   skips it, as the specification requires.
 * - **Values are never put in quotes.** ZXing's page asks for quotes round an SSID or password
 *   that looks like hex (`"CAFE"`), because ZXing's own Android app handed such a value to the
 *   OS as raw hex. Phones today read the quotes as part of the name: the iPhone camera does,
 *   and Android 15's parser does on its newer path, which wraps every SSID in quotes of its
 *   own. Unquoted, both of Android's paths read the name right. A name that looks like hex is
 *   written as it is; only that one retired app misreads it.
 * - **Spaces are kept.** A leading or trailing space is part of an SSID, and both documents
 *   take everything between `S:` and `;` literally, so the code carries it untrimmed.
 */
object WifiQr {
    const val WPA = "WPA"
    const val WEP = "WEP"
    const val OPEN = "nopass"

    /** Modules of white round the code: the QR standard's quiet zone, which scanners rely on. */
    const val QUIET_ZONE = 4

    /** The characters a value escapes with a backslash, as ZXing's format and Android's parser read them. */
    private const val SPECIAL = "\\;,:\""

    /** How OpenWrt reads a wifi-iface's `encryption`, in the order its wifi-scripts decide it. */
    enum class Auth { OPEN, WEP, PSK, PSK_SAE, SAE, OWE, DPP, EAP, UNKNOWN }

    /**
     * The uci `encryption` value as OpenWrt's wifi-scripts read it: the shell
     * `wireless_vif_parse_encryption` (netifd-wireless.sh) and the ucode `parse_encryption`
     * (wifi/iface.uc) that mac80211 runs on since 24.10. Same prefixes, tested in the same
     * order, so "sae-mixed" is mixed before it is SAE and "wpa3" is enterprise before "psk" can
     * claim anything. "sae-compat" is the ucode scripts' WPA2/WPA3 compatibility mode: WPA2 in
     * the beacon's RSN element, so a code must not tell a phone WPA3-only. WEP is only in the
     * shell scripts; the ucode ones dropped it. Cipher suffixes (`+ccmp`, `+tkip`) change
     * nothing here. Anything the scripts would not recognise is [Auth.UNKNOWN] rather than open:
     * a code that says "open" for a network that is not would only fail at the guest's end.
     */
    fun auth(encryption: String): Auth {
        val e = encryption.trim().lowercase()
        return when {
            e.isEmpty() || e == "none" -> Auth.OPEN
            e.startsWith("owe") -> Auth.OWE
            e == "dpp" -> Auth.DPP
            e.startsWith("wpa3") -> Auth.EAP
            e.startsWith("sae-mixed") || e.startsWith("psk3-mixed") || e.startsWith("sae-compat") -> Auth.PSK_SAE
            e.startsWith("sae") || e.startsWith("psk3") -> Auth.SAE
            "psk" in e -> Auth.PSK
            "wpa" in e || "8021x" in e -> Auth.EAP
            "wep" in e -> Auth.WEP
            else -> Auth.UNKNOWN
        }
    }

    /** The code for a configured AP, or why there is none. */
    fun plan(net: WifiNetwork): WifiQrPlan = plan(net.ssid, net.encryption, net.key, net.hidden, net.wepKeys)

    /**
     * The APs in [aps] that are [net] again on another radio, [net] among them: the same name,
     * password, security and hidden flag, so its one code joins every one of them.
     */
    fun copies(net: WifiNetwork, aps: List<WifiNetwork>): List<WifiNetwork> = aps.filter {
        it.mode == "ap" && it.ssid == net.ssid && it.encryption == net.encryption &&
            it.key == net.key && it.hidden == net.hidden
    }

    fun plan(
        ssid: String,
        encryption: String,
        key: String,
        hidden: Boolean = false,
        wepKeys: Map<Int, String> = emptyMap(),
    ): WifiQrPlan {
        if (ssid.isEmpty()) return WifiQrPlan.NoCode(NO_NAME)
        fun keyed(secret: String, make: (String) -> WifiCode): WifiQrPlan =
            if (secret.isEmpty()) WifiQrPlan.NoCode(NO_KEY) else WifiQrPlan.Code(make(secret))
        return when (auth(encryption)) {
            Auth.OPEN -> WifiQrPlan.Code(WifiCode(ssid, "", OPEN, hidden = hidden, label = "OPEN"))
            Auth.PSK -> keyed(key) { WifiCode(ssid, it, WPA, hidden = hidden, label = pskLabel(encryption)) }
            Auth.PSK_SAE -> keyed(key) { WifiCode(ssid, it, WPA, hidden = hidden, label = "WPA2/WPA3") }
            Auth.SAE -> keyed(key) { WifiCode(ssid, it, WPA, wpa3Only = true, hidden = hidden, label = "WPA3") }
            Auth.WEP -> keyed(wepKey(key, wepKeys)) { WifiCode(ssid, it, WEP, hidden = hidden, label = "WEP") }
            Auth.OWE -> WifiQrPlan.NoCode(NO_OWE)
            Auth.DPP -> WifiQrPlan.NoCode(NO_DPP)
            Auth.EAP -> WifiQrPlan.NoCode(NO_EAP)
            Auth.UNKNOWN -> WifiQrPlan.NoCode(
                "No QR code: WrtPulse doesn't know the encryption \"$encryption\", so it can't say how to join.",
            )
        }
    }

    /**
     * WPA, WPA2 or both, by the same tests netifd uses to pick `wpa=1/2/3`: "psk2" anywhere is
     * WPA2, "psk" with "mixed" after it is both, any other psk is the original WPA.
     */
    private fun pskLabel(encryption: String): String {
        val e = encryption.lowercase()
        return when {
            "psk2" in e -> "WPA2"
            Regex("psk.*mixed").containsMatchIn(e) -> "WPA/WPA2"
            else -> "WPA"
        }
    }

    /**
     * The WEP key a phone types, from OpenWrt's options: `key` is an index (1 when unset) into
     * `key1`..`key4`, or the key itself. Only the single digits 1 to 4 are an index, as
     * hostapd.sh's `case "$key" in [1234])` reads it: `00002` is a five-character key. Ten
     * or 26 hex digits are a raw key and stay hex, which is also how a phone reads them from a
     * code; anything else is ASCII, its `s:` dropped.
     */
    private fun wepKey(key: String, wepKeys: Map<Int, String>): String {
        val index = key.ifEmpty { "1" }.takeIf { it.length == 1 && it[0] in '1'..'4' }?.toInt()
        val raw = if (index != null) wepKeys[index].orEmpty() else key
        val hex = raw.isNotEmpty() && raw.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }
        return if (hex && raw.length in setOf(10, 26)) raw else raw.removePrefix("s:")
    }

    /**
     * The `WIFI:` string, fields in the order of the specification's grammar: type, transition
     * disable, SSID, hidden, password, and the closing `;`.
     */
    fun payload(code: WifiCode): String = buildString {
        append("WIFI:T:").append(code.type).append(';')
        if (code.wpa3Only) append("R:1;")
        append("S:").append(escape(code.ssid)).append(';')
        if (code.hidden) append("H:true;")
        if (!code.open) append("P:").append(escape(code.key)).append(';')
        append(';')
    }

    /** Backslash before each of `\ ; , : "`; everything else, spaces included, as it is. */
    fun escape(value: String): String = buildString(value.length + 8) {
        for (c in value) {
            if (c in SPECIAL) append('\\')
            append(c)
        }
    }

    /**
     * The code as a grid of modules, one entry per module and [QUIET_ZONE] modules of white
     * round it. Level M survives a scuffed print or a glare spot and stays small enough for a
     * phone screen. Plain ASCII goes as it is, with no character-set marker. Anything past
     * ASCII goes as UTF-8 with the ECI marker that says so, Latin-1 letters included: a reader
     * given bytes with no marker has to guess, and ZXing's guess, which many Android scanners
     * use, reads three letters like `ÄÖÜ` in a row as Shift_JIS half-width katakana. UTF-8's
     * multi-byte sequences win that guess even where the marker is ignored. (Android's own
     * share codes, SettingsLib's QrCodeGenerator, still send Latin-1 text unmarked.)
     */
    fun encode(payload: String): BitMatrix {
        val hints = mutableMapOf<EncodeHintType, Any>(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to QUIET_ZONE,
        )
        if (payload.any { it.code > 0x7F }) hints[EncodeHintType.CHARACTER_SET] = Charsets.UTF_8.name()
        return QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 0, 0, hints)
    }

    private const val NO_NAME = "No QR code: this network has no name to put in one."
    private const val NO_KEY = "No QR code: the router has no password saved for this network."
    private const val NO_OWE =
        "No QR code: an Enhanced Open (OWE) network has no password to carry, and an iPhone " +
            "reads such a code as a plain open network and fails to join. Guests pick it from " +
            "the Wi-Fi list instead."
    private const val NO_DPP =
        "No QR code: a DPP (Wi-Fi Easy Connect) network enrolls each device through a " +
            "configurator, so there is no password for a code to carry."
    private const val NO_EAP =
        "No QR code: WPA-Enterprise signs each device in through a RADIUS server with its own " +
            "login, so there is no shared password for a code to carry."
}

/**
 * The PNGs "Share as image" writes to the app's cache. Each one carries a network's password
 * in plain text, so [sweep] deletes it once it is [TTL_MS] old. The sweep runs at the next
 * share and at app start, and nothing runs in between, so an image can stay in the app's
 * private cache past that age until one of those comes.
 */
object WifiQrImages {
    /** Under the cache dir; the FileProvider serves this folder and nothing else of the cache. */
    const val DIR = "wifi-qr"

    /**
     * The age at which a sweep deletes an image: well past the time the receiving app needs,
     * since it reads the image while its screen is up.
     */
    const val TTL_MS = 10 * 60_000L

    /** A folder of its own for one image, named by the time it was made so [sweep] can age it. */
    fun folderFor(cacheDir: File, now: Long): File = File(File(cacheDir, DIR), now.toString())

    /** "home-guest-wifi.png" — the name the receiving app shows; the SSID, never the password. */
    fun fileName(ssid: String): String {
        val slug = ssid.map { if (it.isLetterOrDigit() && it.code < 128 || it == '-' || it == '_') it else '-' }
            .joinToString("")
            .replace(Regex("-+"), "-")
            .trim('-')
            .take(40)
        return "${slug.ifEmpty { "network" }}-wifi.png"
    }

    /**
     * Deletes every image older than [TTL_MS], and anything else in the folder: a name that is
     * not a timestamp, or one from the future after a clock change, cannot be aged, so it goes.
     */
    fun sweep(cacheDir: File, now: Long) {
        File(cacheDir, DIR).listFiles()?.forEach { entry ->
            val made = entry.name.toLongOrNull()
            if (made == null || made > now || now - made >= TTL_MS) entry.deleteRecursively()
        }
    }
}
