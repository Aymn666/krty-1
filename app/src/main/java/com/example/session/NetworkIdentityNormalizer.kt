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
    private val IPV4_WITH_OPTIONAL_PORT_REGEX = Regex("^\\d{1,3}(?:\\.\\d{1,3}){3}(?::\\d+)?$")
    private val PORTAL_HOST_REGEX = Regex("^(?:https?://)?c\\.net(?::\\d+)?(?:/.*)?$", RegexOption.IGNORE_CASE)

    fun isPortalUrlOrHost(raw: String?): Boolean {
        val trimmed = raw
            ?.replace(DIRECTIONAL_MARKS_REGEX, "")
            ?.trim()
            ?.removeSurrounding("\"")
            ?.trim()
            .orEmpty()
        if (trimmed.isEmpty()) return false
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower.startsWith("http://") || lower.startsWith("https://")) return true
        if (PORTAL_HOST_REGEX.matches(lower)) return true
        if (IPV4_WITH_OPTIONAL_PORT_REGEX.matches(lower)) return true
        if (lower.contains("://") || lower.startsWith("/")) return true
        if ((lower.contains(".html") || lower.contains(".htm") || lower.contains("/login") || lower.contains("/index") || lower.contains("/status")) &&
            lower.contains("/")
        ) {
            return true
        }
        return lower == "c.net" || lower == "localhost"
    }

    /**
     * Extracts portal host strictly for diagnostic evidence (`portalHost for evidence only`).
     * Never use this return value as SSID or providerKey.
     */
    fun extractPortalHostForEvidence(portalUrlOrHost: String?): String {
        val raw = portalUrlOrHost?.trim().orEmpty()
        if (raw.isBlank()) return ""
        val parsedHost = runCatching {
            val normalized = if (raw.contains("://")) raw else "http://$raw"
            java.net.URI(normalized).host
        }.getOrNull()?.trim().orEmpty()
        if (parsedHost.isNotBlank()) return parsedHost.lowercase(Locale.ROOT)
        return raw.substringBefore('/').substringBefore(':').trim().lowercase(Locale.ROOT)
    }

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
            cleaned.equals(UNKNOWN_SSID_AR, ignoreCase = true) ||
            isPortalUrlOrHost(cleaned)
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
