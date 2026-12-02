package com.example.utils

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import org.json.JSONObject

data class QrBeamPayload(
    val code: String,
    val networkName: String = "",
    val isBeamFormat: Boolean = false
)

class QrMatrixData(
    val size: Int,
    val modules: BooleanArray
) {
    operator fun get(x: Int, y: Int): Boolean = modules[y * size + x]
}

/**
 * Pure offline codec for "Smart Card Beam via QR":
 * - Builds structured payloads (`VOUCHER:<code >` or `VOUCHER:<code>|NET:<network>`)
 * - Generates high-contrast QR bit matrices locally with ZXing (zero internet required)
 * - Parses received QR codes cleanly for instant voucher extraction
 */
object QrBeamCodec {

    private val plainVoucherRegex = Regex("""^[A-Za-z0-9]{6,14}$""")
    private val structuredCodeRegex = Regex("""^[A-Za-z0-9_-]{4,24}$""")
    private val urlQueryVoucherRegex = Regex("""(?i)[?&](?:voucher|username|user|code|pin|card)=([A-Za-z0-9_-]{4,24})""")

    fun buildBeamPayload(code: String, networkName: String = ""): String {
        val cleanCode = code.trim().replace(Regex("\\s+"), "")
        val cleanNetwork = networkName
            .replace("|", " ")
            .replace("\n", " ")
            .replace("\r", " ")
            .trim()
        return if (cleanNetwork.isNotBlank()) {
            "VOUCHER:$cleanCode|NET:$cleanNetwork"
        } else {
            "VOUCHER:$cleanCode"
        }
    }

    fun parseBeamPayload(rawValue: String?): QrBeamPayload? {
        val raw = rawValue
            ?.replace("\u200B", "")
            ?.replace("\uFEFF", "")
            ?.trim()
            ?: return null
        if (raw.isEmpty()) return null

        // 1. Structured VOUCHER / CARD / CODE format: "VOUCHER:6301679399|NET:Alqamar" or multiline
        val normalizedLines = raw.replace('\n', '|').replace('\r', '|')
        val segments = normalizedLines.split('|').map { it.trim() }.filter { it.isNotEmpty() }
        var extractedCode = ""
        var extractedNetwork = ""
        var matchedStructuredPrefix = false

        for (segment in segments) {
            val colonIdx = segment.indexOf(':')
            if (colonIdx > 0) {
                val key = segment.substring(0, colonIdx).trim().uppercase()
                val value = segment.substring(colonIdx + 1).trim()
                when (key) {
                    "VOUCHER", "CARD", "CODE", "PIN" -> {
                        val candidate = value.replace(Regex("\\s+"), "")
                        if (structuredCodeRegex.matches(candidate)) {
                            extractedCode = candidate
                            matchedStructuredPrefix = true
                        }
                    }
                    "NET", "NETWORK", "SSID", "WIFI" -> {
                        if (value.isNotBlank()) {
                            extractedNetwork = value
                        }
                    }
                }
            }
        }
        if (matchedStructuredPrefix && extractedCode.isNotEmpty()) {
            return QrBeamPayload(
                code = extractedCode,
                networkName = extractedNetwork,
                isBeamFormat = true
            )
        }

        // 2. JSON voucher payload fallback
        if (raw.startsWith("{") && raw.endsWith("}")) {
            val json = runCatching { JSONObject(raw) }.getOrNull()
            if (json != null) {
                val jsonCode = listOf("voucher", "code", "card", "pin", "username")
                    .firstNotNullOfOrNull { k -> json.optString(k, "").trim().takeIf { it.isNotEmpty() } }
                    ?.replace(Regex("\\s+"), "")
                    .orEmpty()
                if (structuredCodeRegex.matches(jsonCode)) {
                    val jsonNet = listOf("network", "net", "ssid")
                        .firstNotNullOfOrNull { k -> json.optString(k, "").trim().takeIf { it.isNotEmpty() } }
                        .orEmpty()
                    return QrBeamPayload(
                        code = jsonCode,
                        networkName = jsonNet,
                        isBeamFormat = true
                    )
                }
            }
        }

        // 3. Portal QR URL containing an explicit voucher query parameter
        if (raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) {
            val match = urlQueryVoucherRegex.find(raw)
            val paramCode = match?.groupValues?.getOrNull(1).orEmpty()
            if (paramCode.isNotEmpty() && paramCode.any { it.isDigit() }) {
                return QrBeamPayload(
                    code = paramCode,
                    networkName = "",
                    isBeamFormat = false
                )
            }
            return null
        }

        // 4. Plain printed QR voucher code (must be 6..14 alphanumeric with at least one digit)
        val compact = raw.replace(Regex("\\s+"), "")
        if (plainVoucherRegex.matches(compact) && compact.any { it.isDigit() }) {
            return QrBeamPayload(
                code = compact,
                networkName = "",
                isBeamFormat = false
            )
        }

        return null
    }

    fun generateQrMatrix(content: String): QrMatrixData? {
        if (content.isBlank()) return null
        return runCatching {
            val hints = mapOf(
                EncodeHintType.CHARACTER_SET to "UTF-8",
                EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
                EncodeHintType.MARGIN to 1
            )
            val bitMatrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, hints)
            val size = bitMatrix.width.coerceAtLeast(1)
            val modules = BooleanArray(size * size)
            for (y in 0 until size) {
                val rowOffset = y * size
                for (x in 0 until size) {
                    modules[rowOffset + x] = bitMatrix.get(x, y)
                }
            }
            QrMatrixData(size = size, modules = modules)
        }.getOrNull()
    }

    fun shareCardAsText(
        context: Context,
        code: String,
        networkName: String = ""
    ) {
        val cleanCode = code.trim()
        if (cleanCode.isBlank()) return
        val shareText = buildString {
            append("كرت واي فاي جاهز للاستخدام 📶\n")
            append("رقم الكرت: ")
            append(cleanCode)
            if (networkName.isNotBlank()) {
                append("\nالشبكة: ")
                append(networkName.trim())
            }
        }
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "مشاركة كرت واي فاي")
            putExtra(Intent.EXTRA_TEXT, shareText)
        }
        val chooser = Intent.createChooser(sendIntent, "مشاركة كود الكرت").apply {
            if (findHostActivity(context) == null) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        runCatching { context.startActivity(chooser) }
    }

    tailrec fun findHostActivity(context: Context): Activity? {
        return when (context) {
            is Activity -> context
            is ContextWrapper -> findHostActivity(context.baseContext)
            else -> null
        }
    }
}
