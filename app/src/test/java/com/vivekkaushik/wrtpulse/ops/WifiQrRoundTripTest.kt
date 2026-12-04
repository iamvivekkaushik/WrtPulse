package com.vivekkaushik.wrtpulse.ops

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.Result
import com.google.zxing.client.result.ResultParser
import com.google.zxing.client.result.WifiParsedResult
import com.google.zxing.common.BitMatrix
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Encode → draw → scan → parse, with ZXing's own reader and its own `WIFI:` parser. It stands
 * in for "a phone camera scanning it joins", which a JVM test cannot do: what comes out of the
 * scan has to be, character for character, the name and password the router has.
 */
class WifiQrRoundTripTest {

    /** The code drawn the way the sheet and the PNG draw it: [scale] pixels a module, quiet zone white. */
    private fun scan(matrix: BitMatrix, scale: Int = 4): Result {
        val w = matrix.width * scale
        val h = matrix.height * scale
        val pixels = IntArray(w * h) { i ->
            if (matrix.get((i % w) / scale, (i / w) / scale)) 0xFF0E1413.toInt() else 0xFFFFFFFF.toInt()
        }
        val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(w, h, pixels)))
        return QRCodeReader().decode(bitmap, mapOf(DecodeHintType.TRY_HARDER to true))
    }

    private class Case(
        val ssid: String,
        val encryption: String,
        val key: String,
        val hidden: Boolean = false,
        val wepKeys: Map<Int, String> = emptyMap(),
        /** What a phone has to type: the key, or the WEP key its index points at. */
        val expectKey: String? = key,
        val expectType: String = "WPA",
    )

    private val cases = listOf(
        Case("home-guest", "psk2", "onyx-juniper-granite-harbor"),
        Case("a;b,c:d\"e\\f", "psk2", "p;a,s:s\"w\\o;rd\\"),
        Case("\\;\\", "psk2", ";;;;;;;;"),
        Case("CAFE", "psk2", "12345678"),
        Case("deadbeef", "psk2", "0123456789abcdef".repeat(4)),
        Case("  spaced out  ", "sae-mixed", " leading and trailing "),
        Case("Attic;5G", "sae", "wpa3-only:pass", hidden = true),
        // Anything past ASCII goes as UTF-8 with the character-set marker. Latin-1 sent bare
        // is guessed at by the reader, and three letters like ÄÖÜ in a row read as Shift_JIS.
        Case("Café Müller", "psk2", "pässwörd-señor"),
        Case("ÄÖÜ-Netz", "psk2", "ÄÖÜ-1234"),
        Case("Café ☕ 🏠", "psk2", "pässwörd-ünïcode-ключ"),
        Case("家のWi-Fi", "sae", "パスワード123"),
        Case("Open Café", "none", "", expectKey = null, expectType = "nopass"),
        Case("Open;Hidden", "none", "leftover", hidden = true, expectKey = null, expectType = "nopass"),
        Case("Legacy", "wep-open", "2", wepKeys = mapOf(1 to "s:abcde", 2 to "s:fghij"), expectKey = "fghij", expectType = "WEP"),
        // The longest a router takes: 32 bytes of name, 63 of passphrase, every one escaped.
        Case(";:,\"\\".repeat(6) + "\\;", "psk2", ";:,\"\\".repeat(12) + "\\;:"),
    )

    @Test
    fun `every case scans back to exactly the payload, and ZXing's parser reads the network back`() {
        cases.forEach { c ->
            val code = (WifiQr.plan(c.ssid, c.encryption, c.key, c.hidden, c.wepKeys) as WifiQrPlan.Code).code
            val result = scan(WifiQr.encode(code.payload))
            assertEquals(c.ssid, code.payload, result.text)

            val wifi = ResultParser.parseResult(result) as WifiParsedResult
            assertEquals(c.ssid, c.ssid, wifi.ssid)
            assertEquals(c.ssid, c.expectKey, wifi.password)
            assertEquals(c.ssid, c.expectType, wifi.networkEncryption)
            assertEquals(c.ssid, c.hidden, wifi.isHidden)
        }
    }

    @Test
    fun `the WPA3-only flag is a field ZXing's parser skips, so the network still reads as WPA`() {
        val code = (WifiQr.plan("Casa", "sae", "tr0ub4dor&3") as WifiQrPlan.Code).code
        assertTrue(code.payload.contains(";R:1;"))
        val wifi = ResultParser.parseResult(scan(WifiQr.encode(code.payload))) as WifiParsedResult
        assertEquals("Casa", wifi.ssid)
        assertEquals("tr0ub4dor&3", wifi.password)
        assertEquals("WPA", wifi.networkEncryption)
    }

    @Test
    fun `a plain ASCII code is encoded with no character-set marker, as before`() {
        val payload = "WIFI:T:WPA;S:home-guest;P:onyx-juniper-granite-harbor;;"
        val bare = QRCodeWriter().encode(
            payload, BarcodeFormat.QR_CODE, 0, 0,
            mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to WifiQr.QUIET_ZONE),
        )
        assertEquals(bare, WifiQr.encode(payload))
    }

    @Test
    fun `the matrix carries the quiet zone the scanners need`() {
        val matrix = WifiQr.encode("WIFI:T:WPA;S:a;P:password1;;")
        for (i in 0 until matrix.width) {
            for (q in 0 until WifiQr.QUIET_ZONE) {
                assertTrue(!matrix.get(i, q) && !matrix.get(q, i))
                assertTrue(!matrix.get(i, matrix.height - 1 - q) && !matrix.get(matrix.width - 1 - q, i))
            }
        }
    }
}
