package com.example

import com.example.utils.QrBeamCodec
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QrBeamCodecTest {

    @Test
    fun buildBeamPayloadFormatsWithAndWithoutNetwork() {
        assertEquals(
            "VOUCHER:6301679399",
            QrBeamCodec.buildBeamPayload("6301679399")
        )
        assertEquals(
            "VOUCHER:6301679399|NET:شبكة القمر",
            QrBeamCodec.buildBeamPayload(" 6301679399 ", "شبكة|القمر\n".replace("|", " ").trim())
        )
        assertEquals(
            "VOUCHER:6l6gns7w|NET:Al Qamar",
            QrBeamCodec.buildBeamPayload("6l6gns7w", "Al|Qamar")
        )
    }

    @Test
    fun parseBeamPayloadExtractsStructuredAndPlainFormats() {
        val basic = QrBeamCodec.parseBeamPayload("VOUCHER:6301679399")
        assertNotNull(basic)
        assertEquals("6301679399", basic?.code)
        assertEquals("", basic?.networkName)
        assertTrue(basic?.isBeamFormat == true)

        val withNetwork = QrBeamCodec.parseBeamPayload("VOUCHER:6301679399|NET:شبكة القمر")
        assertNotNull(withNetwork)
        assertEquals("6301679399", withNetwork?.code)
        assertEquals("شبكة القمر", withNetwork?.networkName)
        assertTrue(withNetwork?.isBeamFormat == true)

        val multiline = QrBeamCodec.parseBeamPayload("CARD:987654321\nWIFI:ZainNet")
        assertNotNull(multiline)
        assertEquals("987654321", multiline?.code)
        assertEquals("ZainNet", multiline?.networkName)

        val json = QrBeamCodec.parseBeamPayload("""{"voucher":"6l6gns7w","network":"TestNet"}""")
        assertNotNull(json)
        assertEquals("6l6gns7w", json?.code)
        assertEquals("TestNet", json?.networkName)

        val portalUrl = QrBeamCodec.parseBeamPayload("http://10.0.0.1/login?username=6301679399&dst=http://example.com")
        assertNotNull(portalUrl)
        assertEquals("6301679399", portalUrl?.code)
        assertFalse(portalUrl?.isBeamFormat == true)

        val plainNumeric = QrBeamCodec.parseBeamPayload("6301679399")
        assertEquals("6301679399", plainNumeric?.code)

        val plainAlphaNum = QrBeamCodec.parseBeamPayload("6l6gns7w")
        assertEquals("6l6gns7w", plainAlphaNum?.code)
    }

    @Test
    fun parseBeamPayloadRejectsNonVoucherContent() {
        assertNull(QrBeamCodec.parseBeamPayload(""))
        assertNull(QrBeamCodec.parseBeamPayload("https://google.com"))
        assertNull(QrBeamCodec.parseBeamPayload("helloWorld"))
        assertNull(QrBeamCodec.parseBeamPayload("WIFI:S:HomeNet;T:WPA;P:secret;;"))
    }

    @Test
    fun generateQrMatrixCreatesValidSquareAndRoundTrips() {
        val payload = QrBeamCodec.buildBeamPayload("6301679399", "شبكة القمر")
        val matrix = QrBeamCodec.generateQrMatrix(payload)
        assertNotNull(matrix)
        val data = matrix!!
        assertTrue(data.size >= 21)
        assertTrue(data.modules.any { it })
        assertTrue(data.modules.any { !it })

        // Render scaled modules into a padded grayscale luminance source and decode back with ZXing
        val scale = 8
        val quiet = 4 * scale
        val dim = data.size * scale + quiet * 2
        val pixels = ByteArray(dim * dim) { 0xFF.toByte() }
        for (y in 0 until data.size) {
            for (x in 0 until data.size) {
                if (data[x, y]) {
                    val startX = quiet + x * scale
                    val startY = quiet + y * scale
                    for (dy in 0 until scale) {
                        val rowOffset = (startY + dy) * dim + startX
                        for (dx in 0 until scale) {
                            pixels[rowOffset + dx] = 0x00
                        }
                    }
                }
            }
        }
        val source = object : LuminanceSource(dim, dim) {
            override fun getRow(y: Int, row: ByteArray?): ByteArray {
                val out = if (row != null && row.size >= dim) row else ByteArray(dim)
                System.arraycopy(pixels, y * dim, out, 0, dim)
                return out
            }

            override fun getMatrix(): ByteArray = pixels
        }

        val decodeHints = mapOf(DecodeHintType.CHARACTER_SET to "UTF-8")
        val decoded = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source)), decodeHints).text
        assertEquals(payload, decoded)
        val parsedBack = QrBeamCodec.parseBeamPayload(decoded)
        assertEquals("6301679399", parsedBack?.code)
        assertEquals("شبكة القمر", parsedBack?.networkName)
    }
}
