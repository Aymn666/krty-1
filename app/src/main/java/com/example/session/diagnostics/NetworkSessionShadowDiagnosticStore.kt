package com.example.session.diagnostics

import android.content.Context
import android.content.SharedPreferences
import com.example.session.NetworkDiscoverySource
import com.example.session.NetworkIdentityNormalizer
import com.example.session.NetworkSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Independent, thread-safe circular diagnostic store for Shadow Mode network session telemetry.
 *
 * - Keeps at most [maxEntries] (default 100) sanitized events within [retentionMs] (default 24h).
 * - Never writes to Room, `karti_bubble_fast_prefs`, LastCardByProviderStore, or SettingsDataStore.
 * - Optionally persists asynchronously to an isolated SharedPreferences (`karti_shadow_diagnostics`)
 *   so diagnostics survive activity recreation on real devices without blocking the main thread.
 */
class NetworkSessionShadowDiagnosticStore(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val retentionMs: Long = DEFAULT_RETENTION_MS,
    private val timeProvider: () -> Long = { System.currentTimeMillis() },
    private val persistence: Persistence? = null,
    private val backgroundExecutor: ExecutorService? = null
) {
    interface Persistence {
        fun loadRawJson(): String?
        fun saveRawJson(rawJson: String)
        fun clear()
    }

    init {
        require(maxEntries > 0) { "maxEntries must be > 0" }
        require(retentionMs > 0L) { "retentionMs must be > 0" }
    }

    private val lock = Any()
    private val _events = MutableStateFlow<List<NetworkSessionShadowDiagnosticEvent>>(emptyList())
    val events: StateFlow<List<NetworkSessionShadowDiagnosticEvent>> = _events.asStateFlow()

    init {
        loadFromPersistenceSafely()
    }

    fun recordEvent(event: NetworkSessionShadowDiagnosticEvent): NetworkSessionShadowDiagnosticEvent? {
        val sanitized = sanitizeEvent(event)
        val snapshotToSave: List<NetworkSessionShadowDiagnosticEvent>
        synchronized(lock) {
            val now = timeProvider()
            val cutoff = now - retentionMs
            val active = _events.value.filter { it.timestamp >= cutoff }

            if (sanitized.timestamp < cutoff) {
                _events.value = active
                scheduleSave(active)
                return null
            }

            val last = active.lastOrNull()
            if (last != null && isSemanticDuplicate(last, sanitized)) {
                return null
            }

            val combined = active + sanitized
            val bounded = if (combined.size > maxEntries) {
                combined.takeLast(maxEntries)
            } else {
                combined
            }
            _events.value = bounded
            snapshotToSave = bounded
        }
        scheduleSave(snapshotToSave)
        return sanitized
    }

    fun pruneExpired(): List<NetworkSessionShadowDiagnosticEvent> {
        val bounded: List<NetworkSessionShadowDiagnosticEvent>
        synchronized(lock) {
            val cutoff = timeProvider() - retentionMs
            bounded = _events.value.filter { it.timestamp >= cutoff }
            if (bounded.size != _events.value.size) {
                _events.value = bounded
                scheduleSave(bounded)
            }
        }
        return bounded
    }

    fun clear() {
        synchronized(lock) {
            _events.value = emptyList()
        }
        if (persistence != null) {
            runAsyncSafely { persistence.clear() }
        }
    }

    fun exportSafeSummary(
        currentSession: NetworkSession? = null,
        ssidUnavailableReason: String? = null
    ): String {
        val currentEvents = pruneExpired()
        val builder = StringBuilder()
        builder.append("=== Karti Network Session Shadow Diagnostics ===\n")

        if (currentSession != null) {
            val safeSsid = sanitizeSsid(currentSession.ssid).ifBlank { "غير متاح" }
            val safeProvider = sanitizeTextToken(currentSession.providerKey).ifBlank { "-" }
            val safeSessionId = shortenSessionId(currentSession.sessionId)
            builder.append("[Current Session Snapshot]\n")
            builder.append("isWifiConnected=").append(currentSession.isWifiConnected).append('\n')
            builder.append("ssid=").append(safeSsid).append('\n')
            builder.append("providerKey=").append(safeProvider).append('\n')
            builder.append("sessionId=").append(safeSessionId).append('\n')
            builder.append("networkHandle=").append(currentSession.networkHandle).append('\n')
            builder.append("isSsidMissing=").append(currentSession.isSsidMissing).append('\n')
            if (!ssidUnavailableReason.isNullOrBlank() && (!currentSession.isWifiConnected || currentSession.isSsidMissing)) {
                builder.append("ssidUnavailableReason=").append(sanitizeTextToken(ssidUnavailableReason)).append('\n')
            }
            builder.append("isCaptive=").append(currentSession.isCaptive).append('\n')
            builder.append("isValidated=").append(currentSession.isValidated).append('\n')
            builder.append("discoverySource=").append(currentSession.discoverySource.name).append('\n')
            builder.append("bssid=").append(maskMacAddresses(currentSession.bssid.orEmpty()).ifBlank { "-" }).append('\n')
            builder.append("lastUpdatedAt=").append(
                if (currentSession.lastUpdatedAt > 0L) formatTime(currentSession.lastUpdatedAt) else "-"
            ).append("\n\n")
        }

        builder.append("[Events: ").append(currentEvents.size).append("]\n")
        if (currentEvents.isEmpty()) {
            builder.append("لا توجد أحداث شبكة مسجلة بعد.\n")
        } else {
            currentEvents.asReversed().forEach { event ->
                builder.append(formatTime(event.timestamp))
                    .append(" — ")
                    .append(event.eventType.name)
                    .append('\n')
                if (event.eventType == ShadowDiagnosticEventType.PORTAL_NOTIFICATION) {
                    builder.append("  Session preserved: ").append(if (!event.sessionChanged) "نعم" else "لا").append('\n')
                    builder.append("  Trusted SSID replaced: ").append(if (event.trustedSsidReplaced) "نعم" else "لا").append('\n')
                }
                builder.append("  SSID: ").append(event.ssid.ifBlank { "غير متاح" }).append('\n')
                builder.append("  Provider: ").append(event.providerKey.ifBlank { "-" }).append('\n')
                builder.append("  Session: ").append(event.shortSessionId).append('\n')
                builder.append("  Handle: ").append(event.networkHandle).append('\n')
                builder.append("  Connected: ").append(event.isWifiConnected).append('\n')
                builder.append("  Captive: ").append(if (event.isCaptive) "نعم" else "لا").append('\n')
                builder.append("  Validated: ").append(if (event.isValidated) "نعم" else "لا").append('\n')
                builder.append("  Source: ").append(event.discoverySource.name).append('\n')
                if (event.maskedBssid != "-" && event.maskedBssid.isNotBlank()) {
                    builder.append("  BSSID: ").append(event.maskedBssid).append('\n')
                }
                if (!event.ignoreReason.isNullOrBlank()) {
                    builder.append("  Reason: ").append(event.ignoreReason).append('\n')
                }
            }
        }
        return builder.toString().trimEnd()
    }

    private fun loadFromPersistenceSafely() {
        val raw = runCatching { persistence?.loadRawJson() }.getOrNull().orEmpty()
        if (raw.isBlank()) return
        runCatching {
            val now = timeProvider()
            val cutoff = now - retentionMs
            val array = JSONArray(raw)
            val parsed = ArrayList<NetworkSessionShadowDiagnosticEvent>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val event = decodeEvent(obj) ?: continue
                if (event.timestamp >= cutoff) {
                    parsed.add(sanitizeEvent(event))
                }
            }
            val bounded = if (parsed.size > maxEntries) parsed.takeLast(maxEntries) else parsed
            synchronized(lock) {
                _events.value = bounded
            }
        }
    }

    private fun scheduleSave(snapshot: List<NetworkSessionShadowDiagnosticEvent>) {
        if (persistence == null) return
        val copy = snapshot.toList()
        runAsyncSafely {
            val encoded = encodeEvents(copy)
            persistence.saveRawJson(encoded)
        }
    }

    private fun runAsyncSafely(block: () -> Unit) {
        val executor = backgroundExecutor
        if (executor != null) {
            runCatching { executor.execute { runCatching { block() } } }
        } else {
            runCatching { block() }
        }
    }

    private fun encodeEvents(list: List<NetworkSessionShadowDiagnosticEvent>): String {
        val array = JSONArray()
        for (event in list) {
            val obj = JSONObject().apply {
                put("ts", event.timestamp)
                put("type", event.eventType.name)
                put("sid", event.shortSessionId)
                put("handle", event.networkHandle)
                put("ssid", event.ssid)
                put("provider", event.providerKey)
                put("connected", event.isWifiConnected)
                put("missing", event.isSsidMissing)
                put("captive", event.isCaptive)
                put("validated", event.isValidated)
                put("src", event.discoverySource.name)
                put("changed", event.sessionChanged)
                put("replaced", event.trustedSsidReplaced)
                put("bssid", event.maskedBssid)
                if (!event.ignoreReason.isNullOrBlank()) {
                    put("reason", event.ignoreReason)
                }
            }
            array.put(obj)
        }
        return array.toString()
    }

    private fun decodeEvent(obj: JSONObject): NetworkSessionShadowDiagnosticEvent? {
        val typeName = obj.optString("type", "")
        val eventType = runCatching { ShadowDiagnosticEventType.valueOf(typeName) }.getOrNull() ?: return null
        val sourceName = obj.optString("src", NetworkDiscoverySource.NONE.name)
        val source = runCatching { NetworkDiscoverySource.valueOf(sourceName) }
            .getOrDefault(NetworkDiscoverySource.NONE)
        return NetworkSessionShadowDiagnosticEvent(
            timestamp = obj.optLong("ts", 0L),
            eventType = eventType,
            shortSessionId = obj.optString("sid", "-"),
            networkHandle = obj.optLong("handle", NetworkSession.NO_NETWORK_HANDLE),
            ssid = obj.optString("ssid", ""),
            providerKey = obj.optString("provider", ""),
            isWifiConnected = obj.optBoolean("connected", false),
            isSsidMissing = obj.optBoolean("missing", false),
            isCaptive = obj.optBoolean("captive", false),
            isValidated = obj.optBoolean("validated", false),
            discoverySource = source,
            sessionChanged = obj.optBoolean("changed", false),
            trustedSsidReplaced = obj.optBoolean("replaced", false),
            maskedBssid = obj.optString("bssid", "-"),
            ignoreReason = obj.optString("reason", "").takeIf { it.isNotBlank() }
        )
    }

    private fun sanitizeEvent(
        event: NetworkSessionShadowDiagnosticEvent
    ): NetworkSessionShadowDiagnosticEvent {
        return event.copy(
            shortSessionId = shortenSessionId(event.shortSessionId),
            ssid = sanitizeSsid(event.ssid),
            providerKey = sanitizeTextToken(event.providerKey),
            maskedBssid = sanitizeMaskedBssid(event.maskedBssid),
            ignoreReason = event.ignoreReason?.let(::sanitizeTextToken)?.takeIf { it.isNotBlank() }
        )
    }

    private fun isSemanticDuplicate(
        a: NetworkSessionShadowDiagnosticEvent,
        b: NetworkSessionShadowDiagnosticEvent
    ): Boolean {
        return a.eventType == b.eventType &&
            a.shortSessionId == b.shortSessionId &&
            a.networkHandle == b.networkHandle &&
            a.ssid == b.ssid &&
            a.providerKey == b.providerKey &&
            a.isWifiConnected == b.isWifiConnected &&
            a.isSsidMissing == b.isSsidMissing &&
            a.isCaptive == b.isCaptive &&
            a.isValidated == b.isValidated &&
            a.discoverySource == b.discoverySource &&
            a.sessionChanged == b.sessionChanged &&
            a.trustedSsidReplaced == b.trustedSsidReplaced &&
            a.maskedBssid == b.maskedBssid &&
            a.ignoreReason == b.ignoreReason
    }

    private fun sanitizeSsid(rawSsid: String): String {
        val cleaned = NetworkIdentityNormalizer.cleanSsid(rawSsid)
        return sanitizeTextToken(cleaned)
    }

    private fun sanitizeMaskedBssid(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isBlank() || trimmed == "-") return "-"
        if (ALREADY_MASKED_BSSID_REGEX.matches(trimmed)) return trimmed.lowercase(Locale.ROOT)
        return maskMacAddresses(trimmed).let { masked ->
            if (ALREADY_MASKED_BSSID_REGEX.matches(masked)) masked.lowercase(Locale.ROOT) else "••••"
        }
    }

    private fun sanitizeTextToken(raw: String): String {
        var text = raw
            .replace(Regex("\\s+"), " ")
            .trim()
        if (text.isEmpty()) return ""
        text = URL_WITH_QUERY_REGEX.replace(text, "[url-redacted]")
        text = QUERY_PARAM_REGEX.replace(text, "[query-redacted]")
        text = COOKIE_HEADER_REGEX.replace(text, "[cookie-redacted]")
        text = SECRET_KV_REGEX.replace(text, "[redacted]")
        text = maskMacAddresses(text)
        text = LONG_DIGIT_CODE_REGEX.replace(text, "[code-redacted]")
        return text.trim()
    }

    private fun maskMacAddresses(text: String): String {
        if (text.isBlank()) return text
        return FULL_MAC_REGEX.replace(text) { match ->
            val octets = match.value.split(':', '-')
            if (octets.size == 6) {
                "${octets[0]}:${octets[1]}:••:••:${octets[4]}:${octets[5]}".lowercase(Locale.ROOT)
            } else {
                "••••"
            }
        }
    }

    private fun formatTime(timestampMs: Long): String {
        return runCatching {
            val formatter = SimpleDateFormat("HH:mm:ss", Locale.US)
            formatter.format(Date(timestampMs))
        }.getOrDefault("--:--:--")
    }

    private class SharedPrefsPersistence(
        context: Context
    ) : Persistence {
        private val prefs: SharedPreferences = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        override fun loadRawJson(): String? = prefs.getString(KEY_EVENTS_JSON, null)

        override fun saveRawJson(rawJson: String) {
            prefs.edit().putString(KEY_EVENTS_JSON, rawJson).apply()
        }

        override fun clear() {
            prefs.edit().remove(KEY_EVENTS_JSON).apply()
        }
    }

    companion object {
        const val PREFS_NAME = "karti_shadow_diagnostics"
        private const val KEY_EVENTS_JSON = "shadow_events_json"
        const val DEFAULT_MAX_ENTRIES: Int = 100
        val DEFAULT_RETENTION_MS: Long = TimeUnit.HOURS.toMillis(24)

        private val FULL_MAC_REGEX = Regex("\\b([0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}\\b")
        private val ALREADY_MASKED_BSSID_REGEX = Regex("^[0-9A-Fa-f]{2}:[0-9A-Fa-f]{2}:••:••:[0-9A-Fa-f]{2}:[0-9A-Fa-f]{2}$")
        private val URL_WITH_QUERY_REGEX = Regex("https?://[^\\s]+", RegexOption.IGNORE_CASE)
        private val QUERY_PARAM_REGEX = Regex("\\?[^\\s]+")
        private val COOKIE_HEADER_REGEX = Regex("(set-cookie|cookie)\\s*[:=]\\s*[^\\n]+", RegexOption.IGNORE_CASE)
        private val SECRET_KV_REGEX = Regex("(password|passwd|token|secret|auth|session_key|cardcode|voucher)\\s*[:=]\\s*[^\\s,;]+", RegexOption.IGNORE_CASE)
        private val LONG_DIGIT_CODE_REGEX = Regex("(?<!\\d)\\d{6,}(?!\\d)")

        fun shortenSessionId(sessionId: String?): String {
            val clean = sessionId?.trim().orEmpty()
            return if (clean.isBlank()) "-" else clean.take(6)
        }

        fun create(
            applicationContext: Context,
            maxEntries: Int = DEFAULT_MAX_ENTRIES,
            retentionMs: Long = DEFAULT_RETENTION_MS
        ): NetworkSessionShadowDiagnosticStore {
            val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "KartiShadowDiagIO").apply { isDaemon = true }
            }
            return NetworkSessionShadowDiagnosticStore(
                maxEntries = maxEntries,
                retentionMs = retentionMs,
                persistence = SharedPrefsPersistence(applicationContext),
                backgroundExecutor = ioExecutor
            )
        }
    }
}
