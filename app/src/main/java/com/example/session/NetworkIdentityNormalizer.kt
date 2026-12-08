package com.example.session

import java.util.Locale

/**
 * Pure, side-effect-free SSID cleaner and provider key normalizer.
 * Has zero dependencies on Android Context, SharedPreferences, Room, or legacy stores.
 */
object NetworkIdentityNormalizer {

    private const val UNKNOWN_SSID = "<unknown ssid>"
    private const val UNKNOWN_SSID_AR = "شبكة غير معروفة"
    private val DIRECTIONAL_MARKS_REGEX = Regex("[\\u200E\\u200F\\u202A-\\u202E\\u200B\\uFEFF]")
    private val SEPARATORS_REGEX = Regex("[\\s.#_\\-]+")

    fun cleanSsid(rawSsid: String?): String {
        var cleaned = rawSsid
            ?.replace(DIRECTIONAL_MARKS_REGEX, "")
            ?.trim()
            .orEmpty()
        if (cleaned.length >= 2 && cleaned.startsWith("\"") && cleaned.endsWith("\"")) {
            cleaned = cleaned.substring(1, cleaned.length - 1).trim()
        }
        if (cleaned.isBlank() ||
            cleaned.equals(UNKNOWN_SSID, ignoreCase = true) ||
            cleaned.equals(UNKNOWN_SSID_AR, ignoreCase = true)
        ) {
            return ""
        }
        return cleaned
    }

    fun providerKey(rawSsid: String?): String {
        val cleaned = cleanSsid(rawSsid)
        if (cleaned.isBlank()) return ""

        val compact = cleaned
            .uppercase(Locale.ROOT)
            .trim()
            .replace(DIRECTIONAL_MARKS_REGEX, "")
            .replace(SEPARATORS_REGEX, "")

        return when {
            compact.contains("FADHAA") || compact.contains("FADHA") -> "FADHA"
            compact.contains("AQAMAR") || compact.contains("AGMAR") || compact.contains("AQMAR") -> "AQAMAR"
            compact.contains("SPIDER") -> "SPIDER"
            compact.contains("ATAQ") -> "ATAQ"
            compact.contains("STEP") || compact.contains("STPE") -> "STEP"
            compact.contains("ALHADATH") || compact.contains("HADATH") -> "AL_HADATH"
            else -> compact
                .replace("NET", "")
                .replace("WIFI", "")
                .replace(Regex("(2G|4G|5G)$"), "")
                .replace(Regex("\\d+$"), "")
                .ifBlank { cleaned.uppercase(Locale.ROOT).trim() }
        }
    }
}
