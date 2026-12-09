package com.example.utils

import android.annotation.SuppressLint
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.MacAddress
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.ScanResult
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.net.wifi.WifiNetworkSuggestion
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.example.KartiApplication
import com.example.service.CardDispatchCoordinator
import com.example.session.NetworkIdentityNormalizer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.min

data class AccessPointCandidate(
    val ssid: String,
    val bssid: String,
    val rssiDbm: Int,
    val signalPercent: Int = WifiSignalOptimizer.rssiToPercent(rssiDbm),
    val bars: Int = WifiSignalOptimizer.percentToBars(signalPercent),
    val qualityLabel: String = WifiSignalOptimizer.percentToQualityLabel(signalPercent),
    val frequencyMhz: Int = 2412,
    val bandLabel: String = WifiSignalOptimizer.resolveBandLabel(frequencyMhz, ssid),
    val isOpenNetwork: Boolean = true,
    val capabilities: String = ""
) {
    val shortBssidSuffix: String
        get() = bssid.takeLast(5).uppercase()

    val maskedBssid: String
        get() = WifiSignalOptimizer.maskBssid(bssid)
}

enum class SwitchResult {
    VERIFIED_CONNECTED,
    REQUEST_SENT_WAITING_SYSTEM,
    APP_ONLY_NETWORK_AVAILABLE,
    USER_APPROVAL_REQUIRED,
    SYSTEM_KEPT_OLD_BSSID,
    FAILED,
    UNSUPPORTED_ON_THIS_ANDROID_VERSION
}

data class SwitchDiagnosticReport(
    val beforeSsid: String = "",
    val beforeBssidMasked: String = "",
    val beforeRssiDbm: Int = 0,
    val targetSsid: String = "",
    val targetBssidMasked: String = "",
    val targetRssiDbm: Int = 0,
    val afterSsid: String = "",
    val afterBssidMasked: String = "",
    val afterRssiDbm: Int = 0,
    val methodUsed: String = "",
    val switchResult: SwitchResult = SwitchResult.FAILED,
    val reason: String = "",
    val verified: Boolean = false,
    val timestampMs: Long = 0L
) {
    fun toSafeSummary(): String = buildString {
        append("=== Signal Optimizer Switch Diagnostics ===\n")
        append("Before SSID=").append(beforeSsid.ifBlank { "-" }).append('\n')
        append("Before BSSID=").append(beforeBssidMasked.ifBlank { "-" }).append('\n')
        append("Before RSSI=").append(if (beforeRssiDbm != 0) "$beforeRssiDbm dBm" else "-").append('\n')
        append("Target SSID=").append(targetSsid.ifBlank { "-" }).append('\n')
        append("Target BSSID=").append(targetBssidMasked.ifBlank { "-" }).append('\n')
        append("Target RSSI=").append(if (targetRssiDbm != 0) "$targetRssiDbm dBm" else "-").append('\n')
        append("After SSID=").append(afterSsid.ifBlank { "-" }).append('\n')
        append("After BSSID=").append(afterBssidMasked.ifBlank { "-" }).append('\n')
        append("After RSSI=").append(if (afterRssiDbm != 0) "$afterRssiDbm dBm" else "-").append('\n')
        append("Method used=").append(methodUsed.ifBlank { "-" }).append('\n')
        append("SwitchResult=").append(switchResult.name).append('\n')
        append("Reason=").append(WifiSignalOptimizer.redactMacsInText(reason).ifBlank { "-" }).append('\n')
        append("Verified=").append(if (verified) "نعم" else "لا")
        if (timestampMs > 0L) {
            append('\n').append("Time=").append(
                runCatching {
                    SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(timestampMs))
                }.getOrDefault("--:--:--")
            )
        }
    }
}

data class SystemNetworkSnapshot(
    val ssid: String = "",
    val bssid: String = "",
    val rssiDbm: Int = 0,
    val frequencyMhz: Int = 0,
    val source: String = "",
    val observedAtMs: Long = 0L
)

data class SwitchVerificationEvaluation(
    val result: SwitchResult,
    val verified: Boolean,
    val reason: String,
    val userMessage: String,
    val verifiedAp: AccessPointCandidate? = null
)

sealed interface SignalOptimizerUiState {
    data object Hidden : SignalOptimizerUiState

    data class Scanning(val networkName: String = "") : SignalOptimizerUiState

    data class FoundBetterAp(
        val currentAp: AccessPointCandidate,
        val bestAp: AccessPointCandidate,
        val otherAps: List<AccessPointCandidate>,
        val sameProviderCount: Int
    ) : SignalOptimizerUiState

    data class AlreadyOptimal(
        val currentAp: AccessPointCandidate,
        val otherAps: List<AccessPointCandidate> = emptyList(),
        val sameProviderCount: Int = 1
    ) : SignalOptimizerUiState

    data class Switching(
        val currentAp: AccessPointCandidate,
        val targetAp: AccessPointCandidate,
        val statusNote: String = "تم إرسال طلب الانتقال للنظام. قد يستغرق Android قليلاً قبل التبديل."
    ) : SignalOptimizerUiState

    data class SwitchedSuccess(
        val targetAp: AccessPointCandidate,
        val message: String = "✅ تم التحويل وتأكيد الاتصال بنقطة البث الأقوى!",
        val diagnostic: SwitchDiagnosticReport? = null
    ) : SignalOptimizerUiState

    data class SwitchOutcomeState(
        val result: SwitchResult,
        val message: String,
        val currentAp: AccessPointCandidate,
        val targetAp: AccessPointCandidate,
        val diagnostic: SwitchDiagnosticReport
    ) : SignalOptimizerUiState

    data class SystemApprovalRequired(
        val targetAp: AccessPointCandidate,
        val message: String = "يرجى الموافقة على الاتصال بالنقطة الأقوى من حوار النظام",
        val diagnostic: SwitchDiagnosticReport? = null
    ) : SignalOptimizerUiState

    data class PermissionRequired(val message: String) : SignalOptimizerUiState

    data class LocationOff(
        val message: String = "يرجى تفعيل الموقع مؤقتاً لتمكين البحث عن أفضل إشارة"
    ) : SignalOptimizerUiState

    data class Error(
        val message: String,
        val diagnostic: SwitchDiagnosticReport? = null
    ) : SignalOptimizerUiState
}

/**
 * Smart AP Roaming & Signal Optimizer:
 * - Scans surrounding APs sharing the same network provider root name.
 * - Never declares switch success or updates active network/UI until actual OS Wi-Fi BSSID + SSID
 *   transitions to the target AP (verified over 20-30s polling + NetworkCallback + WifiInfo).
 * - Masks all BSSID MAC addresses in diagnostic reports and never counts opening Settings as success.
 */
object WifiSignalOptimizer {

    const val MIN_IMPROVEMENT_DBM = 10
    const val VERIFICATION_TIMEOUT_MS = 22_000L
    const val VERIFICATION_POLL_INTERVAL_MS = 1_000L
    private const val SCAN_TIMEOUT_MS = 4_000L
    private const val SPECIFIER_TIMEOUT_MS = 15_000L
    private const val UNKNOWN_SSID = "<unknown ssid>"
    private const val DUMMY_BSSID = "02:00:00:00:00:00"
    private val FULL_MAC_REGEX = Regex("(?i)\\b([0-9a-f]{2}:){5}[0-9a-f]{2}\\b")

    private val genericProviderTokens = setOf(
        "net", "wifi", "wlan", "hotspot", "network", "internet", "free", "guest",
        "ap", "st", "5g", "2g", "24g", "4g", "ghz", "mhz", "nt",
        "نت", "شبكة", "واي", "فاي", "انترنت", "الإنترنت", "الانترنت", "مجاناً", "مجاني"
    )

    @Volatile
    private var lastOpenSuggestion: WifiNetworkSuggestion? = null

    @Volatile
    private var activeSpecifierCallback: ConnectivityManager.NetworkCallback? = null

    private val _lastSwitchDiagnostic = MutableStateFlow<SwitchDiagnosticReport?>(null)
    val lastSwitchDiagnostic: StateFlow<SwitchDiagnosticReport?> = _lastSwitchDiagnostic.asStateFlow()

    fun maskBssid(raw: String?): String {
        val norm = normalizeBssid(raw)
        if (norm.isBlank()) return ""
        val parts = norm.split(":")
        return if (parts.size == 6) {
            "${parts[0]}:${parts[1]}:••:••:${parts[5]}"
        } else if (norm.length >= 4) {
            "${norm.take(2)}••${norm.takeLast(2)}"
        } else {
            "••••"
        }
    }

    fun redactMacsInText(text: String): String {
        if (text.isBlank()) return ""
        return FULL_MAC_REGEX.replace(text) { match ->
            maskBssid(match.value)
        }
    }

    fun resetDiagnosticForTesting() {
        _lastSwitchDiagnostic.value = null
    }

    fun normalizeSsid(raw: String?): String {
        val cleaned = raw
            ?.replace("\u200B", "")
            ?.replace("\uFEFF", "")
            ?.trim()
            .orEmpty()
        if (cleaned.isEmpty() || cleaned.equals(UNKNOWN_SSID, ignoreCase = true)) {
            return ""
        }
        return if (cleaned.length >= 2 && cleaned.startsWith("\"") && cleaned.endsWith("\"")) {
            cleaned.substring(1, cleaned.length - 1).trim()
        } else {
            cleaned
        }
    }

    fun normalizeBssid(raw: String?): String {
        val cleaned = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (cleaned.isEmpty() || cleaned == DUMMY_BSSID) return ""
        return cleaned
    }

    fun resolveBandLabel(frequencyMhz: Int, ssid: String = ""): String {
        return when {
            frequencyMhz >= 4900 -> "5G"
            frequencyMhz in 2400..2500 -> "2.4G"
            ssid.contains("5G", ignoreCase = true) || ssid.contains("⑤ⓖ") -> "5G"
            ssid.contains("2.4G", ignoreCase = true) || ssid.contains("2G", ignoreCase = true) -> "2.4G"
            else -> ""
        }
    }

    fun rssiToPercent(rssiDbm: Int): Int {
        if (rssiDbm <= -100) return 0
        if (rssiDbm >= -50) return 100
        return ((rssiDbm + 100) * 2).coerceIn(0, 100)
    }

    fun percentToBars(percent: Int): Int {
        return when {
            percent >= 75 -> 4
            percent >= 55 -> 3
            percent >= 30 -> 2
            else -> 1
        }
    }

    fun percentToQualityLabel(percent: Int): String {
        return when {
            percent >= 75 -> "ممتازة"
            percent >= 55 -> "قوية"
            percent >= 35 -> "متوسطة"
            else -> "ضعيفة"
        }
    }

    fun isOpenCapabilities(capabilities: String?): Boolean {
        val upper = capabilities?.uppercase(Locale.ROOT).orEmpty()
        return !upper.contains("WPA") &&
            !upper.contains("WEP") &&
            !upper.contains("PSK") &&
            !upper.contains("EAP") &&
            !upper.contains("SAE")
    }

    /**
     * Extracts normalized provider brand root words from a hotspot SSID by ignoring tower numbers,
     * frequency tags (2.4G / 5G), decorative symbols (#, _, -), and generic terms ("NET", "WIFI").
     */
    fun extractProviderRoots(ssid: String): List<String> {
        val normalized = normalizeSsid(ssid)
            .replace("⑤", "5")
            .replace("ⓖ", "g")
            .lowercase(Locale.ROOT)
        if (normalized.isBlank()) return emptyList()

        val rawLetterChunks = Regex("""[a-z\u0600-\u06FF]+""")
            .findAll(normalized)
            .map { it.value }
            .toList()

        val roots = mutableListOf<String>()
        for (chunk in rawLetterChunks) {
            if (chunk in genericProviderTokens) continue
            val trimmedNet = if (chunk.length > 5 && chunk.endsWith("net")) {
                chunk.dropLast(3)
            } else {
                chunk
            }
            if (trimmedNet in genericProviderTokens) continue
            if (trimmedNet in setOf("al", "el", "g", "st", "ap")) continue
            if (trimmedNet.length < 3) continue
            val collapsed = collapseConsecutiveChars(trimmedNet)
            if (collapsed.length >= 3) {
                roots.add(collapsed)
            }
        }
        return roots.distinct()
    }

    /**
     * Determines whether two SSIDs belong to the same Wi-Fi hotspot provider.
     */
    fun isSameProviderSsid(currentSsid: String, candidateSsid: String): Boolean {
        val normA = normalizeSsid(currentSsid)
        val normB = normalizeSsid(candidateSsid)
        if (normA.isBlank() || normB.isBlank()) return false
        if (normA.equals(normB, ignoreCase = true)) return true

        val rootsA = extractProviderRoots(normA)
        val rootsB = extractProviderRoots(normB)
        if (rootsA.isEmpty() || rootsB.isEmpty()) {
            return normA.equals(normB, ignoreCase = true)
        }

        for (a in rootsA) {
            for (b in rootsB) {
                if (a == b) return true
                if (a.length >= 4 && b.length >= 4 && (a.startsWith(b) || b.startsWith(a))) {
                    return true
                }
                if (a.length >= 5 && b.length >= 5 && levenshteinDistance(a, b) <= 1) {
                    return true
                }
            }
        }
        return false
    }

    private fun collapseConsecutiveChars(word: String): String {
        if (word.length <= 1) return word
        val sb = StringBuilder(word.length)
        var prev = '\u0000'
        for (ch in word) {
            if (ch != prev) {
                sb.append(ch)
                prev = ch
            }
        }
        return sb.toString()
    }

    private fun levenshteinDistance(a: String, b: String): Int {
        val m = a.length
        val n = b.length
        var prev = IntArray(n + 1) { it }
        var curr = IntArray(n + 1)
        for (i in 1..m) {
            curr[0] = i
            for (j in 1..n) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = min(
                    min(curr[j - 1] + 1, prev[j] + 1),
                    prev[j - 1] + cost
                )
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[n]
    }

    /**
     * Pure deterministic evaluator checking whether the real OS Wi-Fi connection moved to `targetAp`.
     * Never accepts missing/blank BSSID, never accepts `onAvailable` or `bindProcessToNetwork` alone
     * without actual global BSSID transition matching `targetAp.bssid`.
     */
    fun evaluateSwitchVerification(
        beforeSsid: String,
        beforeBssid: String,
        targetAp: AccessPointCandidate,
        observedSnapshot: SystemNetworkSnapshot?,
        methodUsed: String,
        onAvailableReceived: Boolean = false,
        bindProcessToNetworkUsed: Boolean = false,
        userApprovalRequired: Boolean = false,
        timedOutWaitingSystem: Boolean = false
    ): SwitchVerificationEvaluation {
        val normBeforeBssid = normalizeBssid(beforeBssid)
        val normTargetBssid = normalizeBssid(targetAp.bssid)
        val normObservedSsid = normalizeSsid(observedSnapshot?.ssid)
        val normObservedBssid = normalizeBssid(observedSnapshot?.bssid)

        val targetProvider = NetworkIdentityNormalizer.providerKey(targetAp.ssid)
        val observedProvider = NetworkIdentityNormalizer.providerKey(normObservedSsid)
        val ssidMatchesTarget = normObservedSsid.isNotBlank() && (
            normObservedSsid.equals(targetAp.ssid, ignoreCase = true) ||
                isSameProviderSsid(normObservedSsid, targetAp.ssid) ||
                (targetProvider.isNotBlank() && targetProvider == observedProvider)
            )

        if (ssidMatchesTarget && normTargetBssid.isNotBlank() && normObservedBssid == normTargetBssid) {
            val settledRssi = observedSnapshot?.rssiDbm?.takeIf { it in -105..-10 } ?: targetAp.rssiDbm
            val settledFreq = observedSnapshot?.frequencyMhz?.takeIf { it > 0 } ?: targetAp.frequencyMhz
            val pct = rssiToPercent(settledRssi)
            val confirmedAp = targetAp.copy(
                ssid = normObservedSsid.ifBlank { targetAp.ssid },
                bssid = normObservedBssid,
                rssiDbm = settledRssi,
                signalPercent = pct,
                bars = percentToBars(pct),
                qualityLabel = percentToQualityLabel(pct),
                frequencyMhz = settledFreq,
                bandLabel = resolveBandLabel(settledFreq, normObservedSsid.ifBlank { targetAp.ssid })
            )
            return SwitchVerificationEvaluation(
                result = SwitchResult.VERIFIED_CONNECTED,
                verified = true,
                reason = "verified_bssid_and_ssid_match",
                userMessage = "✅ تم التحويل وتأكيد الاتصال بنقطة البث الأقوى!",
                verifiedAp = confirmedAp
            )
        }

        if ((onAvailableReceived && bindProcessToNetworkUsed) ||
            (methodUsed == "WIFI_NETWORK_SPECIFIER" && onAvailableReceived && timedOutWaitingSystem)
        ) {
            return SwitchVerificationEvaluation(
                result = SwitchResult.APP_ONLY_NETWORK_AVAILABLE,
                verified = false,
                reason = "app_only_specifier_did_not_switch_global_wifi",
                userMessage = "تم توفير الشبكة للتطبيق فقط، لكن اتصال الهاتف العام لم يتغير."
            )
        }

        if (userApprovalRequired) {
            return SwitchVerificationEvaluation(
                result = SwitchResult.USER_APPROVAL_REQUIRED,
                verified = false,
                reason = "system_user_approval_required",
                userMessage = "يرجى الموافقة على الاتصال بالنقطة الأقوى من حوار النظام"
            )
        }

        if (normObservedBssid.isBlank()) {
            return SwitchVerificationEvaluation(
                result = SwitchResult.FAILED,
                verified = false,
                reason = "current_bssid_unavailable",
                userMessage = "تعذر تأكيد نقطة البث"
            )
        }

        if (timedOutWaitingSystem) {
            val reason = if (normBeforeBssid.isNotBlank() && normObservedBssid == normBeforeBssid) {
                "system_kept_before_bssid_after_timeout"
            } else {
                "global_bssid_did_not_match_target_after_timeout"
            }
            return SwitchVerificationEvaluation(
                result = SwitchResult.SYSTEM_KEPT_OLD_BSSID,
                verified = false,
                reason = reason,
                userMessage = "النظام أبقى الهاتف على نقطة البث الحالية. يمكنك الاقتراب من النقطة الأقوى أو فتح إعدادات Wi‑Fi."
            )
        }

        return SwitchVerificationEvaluation(
            result = SwitchResult.REQUEST_SENT_WAITING_SYSTEM,
            verified = false,
            reason = "waiting_for_os_bssid_change",
            userMessage = "تم إرسال طلب الانتقال للنظام. قد يستغرق Android قليلاً قبل التبديل."
        )
    }

    /**
     * Evaluates whether a general reconnect actually moved the device to a new BSSID on the provider.
     */
    fun evaluateForceReconnectVerification(
        beforeSsid: String,
        beforeBssid: String,
        observedSnapshot: SystemNetworkSnapshot?,
        timedOutWaitingSystem: Boolean
    ): SwitchVerificationEvaluation {
        val normBeforeBssid = normalizeBssid(beforeBssid)
        val normObservedSsid = normalizeSsid(observedSnapshot?.ssid)
        val normObservedBssid = normalizeBssid(observedSnapshot?.bssid)

        if (normObservedBssid.isBlank()) {
            return SwitchVerificationEvaluation(
                result = SwitchResult.FAILED,
                verified = false,
                reason = "current_bssid_unavailable_after_reconnect",
                userMessage = "تعذر تأكيد نقطة البث"
            )
        }

        val movedToDifferentBssid = normBeforeBssid.isNotBlank() && normObservedBssid != normBeforeBssid
        if (movedToDifferentBssid && normObservedSsid.isNotBlank()) {
            val rssi = observedSnapshot?.rssiDbm?.takeIf { it in -105..-10 } ?: -70
            val freq = observedSnapshot?.frequencyMhz?.takeIf { it > 0 } ?: 2412
            val pct = rssiToPercent(rssi)
            val confirmedAp = AccessPointCandidate(
                ssid = normObservedSsid,
                bssid = normObservedBssid,
                rssiDbm = rssi,
                signalPercent = pct,
                frequencyMhz = freq,
                bandLabel = resolveBandLabel(freq, normObservedSsid),
                isOpenNetwork = true
            )
            return SwitchVerificationEvaluation(
                result = SwitchResult.VERIFIED_CONNECTED,
                verified = true,
                reason = "reconnect_verified_new_bssid",
                userMessage = "✅ تم التحويل وتأكيد الاتصال بنقطة بث جديدة (${pct}%)",
                verifiedAp = confirmedAp
            )
        }

        return if (timedOutWaitingSystem) {
            SwitchVerificationEvaluation(
                result = SwitchResult.SYSTEM_KEPT_OLD_BSSID,
                verified = false,
                reason = "system_kept_same_bssid_after_reconnect",
                userMessage = "النظام أبقى الهاتف على نقطة البث الحالية. يمكنك الاقتراب من النقطة الأقوى أو فتح إعدادات Wi‑Fi."
            )
        } else {
            SwitchVerificationEvaluation(
                result = SwitchResult.REQUEST_SENT_WAITING_SYSTEM,
                verified = false,
                reason = "waiting_for_reconnect_bssid_change",
                userMessage = "تم إرسال طلب إعادة التقييم للنظام."
            )
        }
    }

    fun recordManualSettingsOpen(
        currentAp: AccessPointCandidate?,
        targetAp: AccessPointCandidate?
    ) {
        val prev = _lastSwitchDiagnostic.value
        val report = SwitchDiagnosticReport(
            beforeSsid = currentAp?.ssid ?: prev?.beforeSsid.orEmpty(),
            beforeBssidMasked = maskBssid(currentAp?.bssid).ifBlank { prev?.beforeBssidMasked.orEmpty() },
            beforeRssiDbm = currentAp?.rssiDbm ?: prev?.beforeRssiDbm ?: 0,
            targetSsid = targetAp?.ssid ?: prev?.targetSsid.orEmpty(),
            targetBssidMasked = maskBssid(targetAp?.bssid).ifBlank { prev?.targetBssidMasked.orEmpty() },
            targetRssiDbm = targetAp?.rssiDbm ?: prev?.targetRssiDbm ?: 0,
            afterSsid = prev?.afterSsid.orEmpty(),
            afterBssidMasked = prev?.afterBssidMasked.orEmpty(),
            afterRssiDbm = prev?.afterRssiDbm ?: 0,
            methodUsed = "SETTINGS_PANEL",
            switchResult = SwitchResult.USER_APPROVAL_REQUIRED,
            reason = "opened_system_wifi_settings_panel",
            verified = false,
            timestampMs = System.currentTimeMillis()
        )
        _lastSwitchDiagnostic.value = report
    }

    /**
     * Opens Android's built-in Wi-Fi Panel (API 29+) or Settings screen so the user can manually switch.
     * Never declares switch success or sets verified=true.
     */
    fun openSystemWifiChooser(
        context: Context,
        currentAp: AccessPointCandidate? = null,
        targetAp: AccessPointCandidate? = null
    ): Boolean {
        recordManualSettingsOpen(currentAp, targetAp)
        val panelIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Intent(Settings.Panel.ACTION_WIFI)
        } else {
            Intent(Settings.ACTION_WIFI_SETTINGS)
        }
        val launchedPanel = runCatching {
            val intent = Intent(panelIntent).apply {
                if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
        if (launchedPanel) return true

        return runCatching {
            val fallback = Intent(Settings.ACTION_WIFI_SETTINGS).apply {
                if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(fallback)
            true
        }.getOrDefault(false)
    }

    fun buildRedactedDiagnosticSummary(): String {
        return _lastSwitchDiagnostic.value?.toSafeSummary()
            ?: "لا توجد محاولة تبديل مسجلة في قناص الإشارة بعد."
    }

    /**
     * Pure deterministic evaluator filtering all scanned APs from the same provider,
     * sorting them from strongest to weakest, and checking if any AP exceeds the current AP
     * by >= minImprovementDbm (default +10 dBm).
     */
    fun evaluateRoamingDecision(
        currentAp: AccessPointCandidate,
        scannedAps: List<AccessPointCandidate>,
        minImprovementDbm: Int = MIN_IMPROVEMENT_DBM
    ): SignalOptimizerUiState {
        val currentBssidNorm = currentAp.bssid.lowercase(Locale.ROOT)
        val deduplicatedSameProvider = LinkedHashMap<String, AccessPointCandidate>()

        for (ap in scannedAps) {
            if (!isSameProviderSsid(currentAp.ssid, ap.ssid)) continue
            val bssidKey = ap.bssid.lowercase(Locale.ROOT)
            if (bssidKey.isBlank()) continue
            val existing = deduplicatedSameProvider[bssidKey]
            if (existing == null || ap.rssiDbm > existing.rssiDbm) {
                deduplicatedSameProvider[bssidKey] = ap.copy(bssid = bssidKey)
            }
        }

        val matchingCurrent = deduplicatedSameProvider[currentBssidNorm]
        val resolvedCurrent = if (matchingCurrent != null) {
            val chosenRssi = if (currentAp.rssiDbm !in -105..-10) {
                matchingCurrent.rssiDbm
            } else {
                matchingCurrent.rssiDbm.coerceAtLeast(currentAp.rssiDbm - 4)
            }
            val pct = rssiToPercent(chosenRssi)
            currentAp.copy(
                ssid = matchingCurrent.ssid.ifBlank { currentAp.ssid },
                rssiDbm = chosenRssi,
                signalPercent = pct,
                bars = percentToBars(pct),
                qualityLabel = percentToQualityLabel(pct),
                frequencyMhz = matchingCurrent.frequencyMhz,
                bandLabel = resolveBandLabel(matchingCurrent.frequencyMhz, matchingCurrent.ssid),
                isOpenNetwork = matchingCurrent.isOpenNetwork,
                capabilities = matchingCurrent.capabilities
            )
        } else {
            currentAp
        }

        val otherAps = deduplicatedSameProvider.values
            .filter { it.bssid != currentBssidNorm }
            .sortedByDescending { it.rssiDbm }

        val sameProviderCount = (otherAps.size + 1).coerceAtLeast(deduplicatedSameProvider.size)
        val bestAlternate = otherAps.firstOrNull()

        val hasClearAdvantage = bestAlternate != null &&
            (bestAlternate.rssiDbm - resolvedCurrent.rssiDbm) >= minImprovementDbm

        return if (hasClearAdvantage && bestAlternate != null) {
            SignalOptimizerUiState.FoundBetterAp(
                currentAp = resolvedCurrent,
                bestAp = bestAlternate,
                otherAps = otherAps,
                sameProviderCount = sameProviderCount
            )
        } else {
            SignalOptimizerUiState.AlreadyOptimal(
                currentAp = resolvedCurrent,
                otherAps = otherAps,
                sameProviderCount = sameProviderCount
            )
        }
    }

    @SuppressLint("MissingPermission")
    suspend fun scanAndEvaluate(context: Context): SignalOptimizerUiState = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return@withContext SignalOptimizerUiState.Error("خدمة الواي فاي غير متوفرة على هذا الجهاز.")

        if (!wifiManager.isWifiEnabled) {
            return@withContext SignalOptimizerUiState.Error("الواي فاي مغلق حالياً. يرجى تشغيل الواي فاي والاتصال بالشبكة أولاً.")
        }

        if (!PermissionHelper.isLocationGranted(appContext)) {
            return@withContext SignalOptimizerUiState.PermissionRequired(
                "يتطلب نظام أندرويد صلاحية الموقع والأجهزة القريبة لفحص جميع أبراج الواي فاي المحيطة."
            )
        }

        if (!PermissionHelper.isLocationEnabled(appContext)) {
            return@withContext SignalOptimizerUiState.LocationOff(
                "يرجى تفعيل الموقع مؤقتاً لتمكين البحث عن أفضل إشارة"
            )
        }

        val currentInfo = resolveActiveWifiInfo(appContext, wifiManager)
            ?: return@withContext SignalOptimizerUiState.Error(
                "أنت غير متصل بشبكة واي فاي حالياً. اتصل بالشبكة أولاً ثم اضغط تحسين الاتصال."
            )

        val currentSsid = normalizeSsid(currentInfo.ssid)
        val currentBssid = normalizeBssid(currentInfo.bssid)
        if (currentSsid.isBlank() || currentBssid.isBlank()) {
            return@withContext SignalOptimizerUiState.Error(
                "تعذر قراءة بيانات نقطة البث الحالية. يرجى تفعيل الموقع مؤقتاً ثم إعادة الفحص."
            )
        }

        val currentRssi = currentInfo.rssi.takeIf { it in -105..-10 } ?: -70
        val currentFreq = currentInfo.frequency.takeIf { it > 0 } ?: 2412
        val currentAp = AccessPointCandidate(
            ssid = currentSsid,
            bssid = currentBssid,
            rssiDbm = currentRssi,
            signalPercent = rssiToPercent(currentRssi),
            frequencyMhz = currentFreq,
            bandLabel = resolveBandLabel(currentFreq, currentSsid),
            isOpenNetwork = true
        )

        val scanResults = performFreshWifiScan(appContext, wifiManager)
        val candidates = scanResults.mapNotNull { result -> toCandidateOrNull(result) }

        val updatedCurrentAp = candidates
            .firstOrNull { it.bssid == currentBssid }
            ?.let { matched ->
                currentAp.copy(
                    isOpenNetwork = matched.isOpenNetwork,
                    capabilities = matched.capabilities,
                    frequencyMhz = matched.frequencyMhz,
                    bandLabel = resolveBandLabel(matched.frequencyMhz, currentSsid)
                )
            } ?: currentAp

        evaluateRoamingDecision(
            currentAp = updatedCurrentAp,
            scannedAps = candidates
        )
    }

    /**
     * Attempts to switch to `targetAp`, then verifies real OS BSSID + SSID for up to 22 seconds.
     * NEVER updates `CardDispatchCoordinator` or returns `SwitchedSuccess` unless real OS BSSID == targetAp.bssid.
     */
    @SuppressLint("MissingPermission")
    suspend fun switchToStrongerAp(
        context: Context,
        currentAp: AccessPointCandidate,
        targetAp: AccessPointCandidate
    ): SignalOptimizerUiState = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return@withContext SignalOptimizerUiState.Error("تعذر الوصول لخدمة الواي فاي لإتمام التحويل.")
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

        if (!wifiManager.isWifiEnabled) {
            return@withContext SignalOptimizerUiState.Error("الواي فاي مغلق حالياً.")
        }

        val baselineSnapshot = readSystemNetworkSnapshot(appContext, wifiManager, cm)
        val beforeSsid = baselineSnapshot?.ssid?.ifBlank { currentAp.ssid } ?: currentAp.ssid
        val beforeBssid = normalizeBssid(baselineSnapshot?.bssid).ifBlank { normalizeBssid(currentAp.bssid) }
        val beforeRssi = baselineSnapshot?.rssiDbm?.takeIf { it in -105..-10 } ?: currentAp.rssiDbm

        val targetMac = runCatching { MacAddress.fromString(targetAp.bssid) }.getOrNull()

        // Pre-Q (Android 8/9): use legacy WifiConfiguration with explicit SSID + BSSID
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val methodUsed = "LEGACY_WIFI_CONFIG"
            val initiated = switchViaLegacyWifiConfiguration(wifiManager, targetAp)
            if (!initiated) {
                val snap = readSystemNetworkSnapshot(appContext, wifiManager, cm)
                val report = buildReport(
                    beforeSsid = beforeSsid,
                    beforeBssid = beforeBssid,
                    beforeRssi = beforeRssi,
                    targetAp = targetAp,
                    afterSnapshot = snap,
                    methodUsed = methodUsed,
                    result = SwitchResult.FAILED,
                    reason = "legacy_wifi_configuration_failed",
                    verified = false
                )
                _lastSwitchDiagnostic.value = report
                return@withContext SignalOptimizerUiState.SwitchOutcomeState(
                    result = SwitchResult.FAILED,
                    message = "تعذر إعداد الاتصال بنقطة البث الجديدة على هذا الإصدار.",
                    currentAp = currentAp,
                    targetAp = targetAp,
                    diagnostic = report
                )
            }
            return@withContext pollAndFinalizeSwitch(
                appContext = appContext,
                wifiManager = wifiManager,
                cm = cm,
                beforeSsid = beforeSsid,
                beforeBssid = beforeBssid,
                beforeRssi = beforeRssi,
                currentAp = currentAp,
                targetAp = targetAp,
                methodUsed = methodUsed,
                onAvailableReceived = false,
                bindProcessToNetworkUsed = false,
                userApprovalRequired = false
            )
        }

        // Android 10+ (API 29+):
        var methodUsed = "WIFI_NETWORK_SUGGESTION"
        var onAvailableReceived = false
        var userApprovalRequired = false

        @Suppress("DEPRECATION")
        runCatching { wifiManager.disconnect() }
        delay(240L)

        // Try WifiNetworkSpecifier to request association, then immediately release the restricted
        // callback so OS public internet traffic is not trapped in an app-only request.
        if (cm != null && targetAp.isOpenNetwork && targetMac != null) {
            methodUsed = "WIFI_NETWORK_SPECIFIER"
            val specifierResult = requestSpecificApViaNetworkSpecifier(
                cm = cm,
                ssid = targetAp.ssid,
                bssidMac = targetMac
            )
            when (specifierResult) {
                is SpecifierOutcome.Available -> {
                    onAvailableReceived = true
                    releaseSpecifierCallback(cm, specifierResult.callback)
                    runCatching { cm.bindProcessToNetwork(null) }
                    delay(350L)
                    if (resolveActiveWifiInfo(appContext, wifiManager) == null) {
                        @Suppress("DEPRECATION")
                        runCatching { wifiManager.reconnect() }
                    }
                }
                SpecifierOutcome.Unavailable -> {
                    userApprovalRequired = true
                }
                SpecifierOutcome.Timeout -> {
                    userApprovalRequired = true
                }
            }
        }

        // Also submit WifiNetworkSuggestion on API 29+ as a system-level recommendation
        if (targetAp.isOpenNetwork && targetMac != null) {
            lastOpenSuggestion?.let { prev ->
                runCatching { wifiManager.removeNetworkSuggestions(listOf(prev)) }
            }
            val suggestion = WifiNetworkSuggestion.Builder()
                .setSsid(targetAp.ssid)
                .setBssid(targetMac)
                .setPriority(1000)
                .setIsAppInteractionRequired(false)
                .build()
            val addStatus = runCatching { wifiManager.addNetworkSuggestions(listOf(suggestion)) }
                .getOrDefault(WifiManager.STATUS_NETWORK_SUGGESTIONS_ERROR_INTERNAL)
            lastOpenSuggestion = suggestion
            if (!onAvailableReceived) {
                methodUsed = "WIFI_NETWORK_SUGGESTION"
            }
            if (addStatus != WifiManager.STATUS_NETWORK_SUGGESTIONS_SUCCESS) {
                userApprovalRequired = true
            }
        }

        @Suppress("DEPRECATION")
        runCatching { wifiManager.reconnect() }

        return@withContext pollAndFinalizeSwitch(
            appContext = appContext,
            wifiManager = wifiManager,
            cm = cm,
            beforeSsid = beforeSsid,
            beforeBssid = beforeBssid,
            beforeRssi = beforeRssi,
            currentAp = currentAp,
            targetAp = targetAp,
            methodUsed = methodUsed,
            onAvailableReceived = onAvailableReceived,
            bindProcessToNetworkUsed = false,
            userApprovalRequired = userApprovalRequired
        )
    }

    /**
     * Polls real OS Wi-Fi state every 1s for up to 22s + listens to ConnectivityManager NetworkCallback
     * and NetworkSessionRepository until BSSID+SSID actually change to `targetAp`, or reports honest failure.
     */
    @SuppressLint("MissingPermission")
    private suspend fun pollAndFinalizeSwitch(
        appContext: Context,
        wifiManager: WifiManager,
        cm: ConnectivityManager?,
        beforeSsid: String,
        beforeBssid: String,
        beforeRssi: Int,
        currentAp: AccessPointCandidate,
        targetAp: AccessPointCandidate,
        methodUsed: String,
        onAvailableReceived: Boolean,
        bindProcessToNetworkUsed: Boolean,
        userApprovalRequired: Boolean
    ): SignalOptimizerUiState {
        val latestCallbackSnapshot = java.util.concurrent.atomic.AtomicReference<SystemNetworkSnapshot?>(null)
        var callbackRegistered = false
        val wifiCallback = if (cm != null) {
            object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                    if (!networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val info = networkCapabilities.transportInfo as? WifiInfo
                        val ssid = normalizeSsid(info?.ssid)
                        val bssid = normalizeBssid(info?.bssid)
                        if (ssid.isNotBlank() || bssid.isNotBlank()) {
                            latestCallbackSnapshot.set(
                                SystemNetworkSnapshot(
                                    ssid = ssid,
                                    bssid = bssid,
                                    rssiDbm = info?.rssi?.takeIf { it in -105..-10 } ?: 0,
                                    frequencyMhz = info?.frequency?.takeIf { it > 0 } ?: 0,
                                    source = "CONNECTIVITY_CALLBACK",
                                    observedAtMs = System.currentTimeMillis()
                                )
                            )
                        }
                    }
                }
            }
        } else null

        if (cm != null && wifiCallback != null) {
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            callbackRegistered = runCatching {
                cm.registerNetworkCallback(req, wifiCallback)
                true
            }.getOrDefault(false)
        }

        try {
            val totalSteps = (VERIFICATION_TIMEOUT_MS / VERIFICATION_POLL_INTERVAL_MS).toInt().coerceAtLeast(1)
            var lastSnapshot: SystemNetworkSnapshot? = null
            for (step in 1..totalSteps) {
                delay(VERIFICATION_POLL_INTERVAL_MS)
                val pollSnap = readSystemNetworkSnapshot(appContext, wifiManager, cm)
                val cbSnap = latestCallbackSnapshot.get()
                val merged = mergePreferredSnapshot(pollSnap, cbSnap)
                lastSnapshot = merged

                val midEval = evaluateSwitchVerification(
                    beforeSsid = beforeSsid,
                    beforeBssid = beforeBssid,
                    targetAp = targetAp,
                    observedSnapshot = merged,
                    methodUsed = methodUsed,
                    onAvailableReceived = onAvailableReceived,
                    bindProcessToNetworkUsed = bindProcessToNetworkUsed,
                    userApprovalRequired = false,
                    timedOutWaitingSystem = false
                )
                if (midEval.result == SwitchResult.VERIFIED_CONNECTED && midEval.verifiedAp != null) {
                    val report = buildReport(
                        beforeSsid = beforeSsid,
                        beforeBssid = beforeBssid,
                        beforeRssi = beforeRssi,
                        targetAp = targetAp,
                        afterSnapshot = merged,
                        methodUsed = methodUsed,
                        result = SwitchResult.VERIFIED_CONNECTED,
                        reason = midEval.reason,
                        verified = true
                    )
                    _lastSwitchDiagnostic.value = report
                    WifiPortalHelper.bindToWifiNetwork(appContext)
                    CardDispatchCoordinator.updateDetectedNetwork(appContext, midEval.verifiedAp.ssid)
                    return SignalOptimizerUiState.SwitchedSuccess(
                        targetAp = midEval.verifiedAp,
                        message = midEval.userMessage,
                        diagnostic = report
                    )
                }
            }

            val finalEval = evaluateSwitchVerification(
                beforeSsid = beforeSsid,
                beforeBssid = beforeBssid,
                targetAp = targetAp,
                observedSnapshot = lastSnapshot,
                methodUsed = methodUsed,
                onAvailableReceived = onAvailableReceived,
                bindProcessToNetworkUsed = bindProcessToNetworkUsed,
                userApprovalRequired = userApprovalRequired && !onAvailableReceived,
                timedOutWaitingSystem = true
            )
            val finalReport = buildReport(
                beforeSsid = beforeSsid,
                beforeBssid = beforeBssid,
                beforeRssi = beforeRssi,
                targetAp = targetAp,
                afterSnapshot = lastSnapshot,
                methodUsed = methodUsed,
                result = finalEval.result,
                reason = finalEval.reason,
                verified = false
            )
            _lastSwitchDiagnostic.value = finalReport

            val refreshedCurrentAp = lastSnapshot?.let { snap ->
                val actualRssi = snap.rssiDbm.takeIf { it in -105..-10 } ?: currentAp.rssiDbm
                val pct = rssiToPercent(actualRssi)
                currentAp.copy(
                    ssid = snap.ssid.ifBlank { currentAp.ssid },
                    bssid = normalizeBssid(snap.bssid).ifBlank { currentAp.bssid },
                    rssiDbm = actualRssi,
                    signalPercent = pct,
                    bars = percentToBars(pct),
                    qualityLabel = percentToQualityLabel(pct),
                    frequencyMhz = snap.frequencyMhz.takeIf { it > 0 } ?: currentAp.frequencyMhz
                )
            } ?: currentAp

            return SignalOptimizerUiState.SwitchOutcomeState(
                result = finalEval.result,
                message = finalEval.userMessage,
                currentAp = refreshedCurrentAp,
                targetAp = targetAp,
                diagnostic = finalReport
            )
        } finally {
            if (callbackRegistered && cm != null && wifiCallback != null) {
                runCatching { cm.unregisterNetworkCallback(wifiCallback) }
            }
        }
    }

    /**
     * Triggers disconnect() + reconnect() and verifies over 20s whether the device actually moved
     * to a different BSSID. Never emits `SwitchedSuccess` if the OS remained on the same BSSID.
     */
    @SuppressLint("MissingPermission")
    suspend fun forceReconnectStrongest(context: Context): SignalOptimizerUiState = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return@withContext SignalOptimizerUiState.Error("تعذر الوصول لخدمة الواي فاي.")
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

        if (!wifiManager.isWifiEnabled) {
            return@withContext SignalOptimizerUiState.Error("الواي فاي مغلق حالياً. يرجى تشغيل الواي فاي أولاً.")
        }

        val beforeSnapshot = readSystemNetworkSnapshot(appContext, wifiManager, cm)
        val beforeSsid = beforeSnapshot?.ssid.orEmpty()
        val beforeBssid = normalizeBssid(beforeSnapshot?.bssid)
        val beforeRssi = beforeSnapshot?.rssiDbm?.takeIf { it in -105..-10 } ?: -70
        val beforeAp = AccessPointCandidate(
            ssid = beforeSsid.ifBlank { "Wi-Fi" },
            bssid = beforeBssid,
            rssiDbm = beforeRssi
        )

        @Suppress("DEPRECATION")
        runCatching { wifiManager.disconnect() }
        delay(350L)
        @Suppress("DEPRECATION")
        runCatching { wifiManager.reconnect() }

        val totalSteps = (VERIFICATION_TIMEOUT_MS / VERIFICATION_POLL_INTERVAL_MS).toInt().coerceAtLeast(1)
        var lastSnapshot: SystemNetworkSnapshot? = null
        for (step in 1..totalSteps) {
            delay(VERIFICATION_POLL_INTERVAL_MS)
            val snap = readSystemNetworkSnapshot(appContext, wifiManager, cm)
            lastSnapshot = snap
            val eval = evaluateForceReconnectVerification(
                beforeSsid = beforeSsid,
                beforeBssid = beforeBssid,
                observedSnapshot = snap,
                timedOutWaitingSystem = false
            )
            if (eval.result == SwitchResult.VERIFIED_CONNECTED && eval.verifiedAp != null) {
                val report = buildReport(
                    beforeSsid = beforeSsid,
                    beforeBssid = beforeBssid,
                    beforeRssi = beforeRssi,
                    targetAp = eval.verifiedAp,
                    afterSnapshot = snap,
                    methodUsed = "FORCE_RECONNECT",
                    result = SwitchResult.VERIFIED_CONNECTED,
                    reason = eval.reason,
                    verified = true
                )
                _lastSwitchDiagnostic.value = report
                WifiPortalHelper.bindToWifiNetwork(appContext)
                CardDispatchCoordinator.updateDetectedNetwork(appContext, eval.verifiedAp.ssid)
                return@withContext SignalOptimizerUiState.SwitchedSuccess(
                    targetAp = eval.verifiedAp,
                    message = eval.userMessage,
                    diagnostic = report
                )
            }
        }

        val finalEval = evaluateForceReconnectVerification(
            beforeSsid = beforeSsid,
            beforeBssid = beforeBssid,
            observedSnapshot = lastSnapshot,
            timedOutWaitingSystem = true
        )
        val finalReport = buildReport(
            beforeSsid = beforeSsid,
            beforeBssid = beforeBssid,
            beforeRssi = beforeRssi,
            targetAp = beforeAp,
            afterSnapshot = lastSnapshot,
            methodUsed = "FORCE_RECONNECT",
            result = finalEval.result,
            reason = finalEval.reason,
            verified = false
        )
        _lastSwitchDiagnostic.value = finalReport

        val actualCurrentAp = lastSnapshot?.let { snap ->
            val rssi = snap.rssiDbm.takeIf { it in -105..-10 } ?: beforeRssi
            AccessPointCandidate(
                ssid = snap.ssid.ifBlank { beforeAp.ssid },
                bssid = normalizeBssid(snap.bssid).ifBlank { beforeBssid },
                rssiDbm = rssi
            )
        } ?: beforeAp

        SignalOptimizerUiState.SwitchOutcomeState(
            result = finalEval.result,
            message = finalEval.userMessage,
            currentAp = actualCurrentAp,
            targetAp = beforeAp,
            diagnostic = finalReport
        )
    }

    private fun buildReport(
        beforeSsid: String,
        beforeBssid: String,
        beforeRssi: Int,
        targetAp: AccessPointCandidate,
        afterSnapshot: SystemNetworkSnapshot?,
        methodUsed: String,
        result: SwitchResult,
        reason: String,
        verified: Boolean
    ): SwitchDiagnosticReport {
        return SwitchDiagnosticReport(
            beforeSsid = beforeSsid,
            beforeBssidMasked = maskBssid(beforeBssid),
            beforeRssiDbm = beforeRssi,
            targetSsid = targetAp.ssid,
            targetBssidMasked = maskBssid(targetAp.bssid),
            targetRssiDbm = targetAp.rssiDbm,
            afterSsid = normalizeSsid(afterSnapshot?.ssid),
            afterBssidMasked = maskBssid(afterSnapshot?.bssid),
            afterRssiDbm = afterSnapshot?.rssiDbm ?: 0,
            methodUsed = methodUsed,
            switchResult = result,
            reason = redactMacsInText(reason),
            verified = verified,
            timestampMs = System.currentTimeMillis()
        )
    }

    private fun mergePreferredSnapshot(
        primary: SystemNetworkSnapshot?,
        secondary: SystemNetworkSnapshot?
    ): SystemNetworkSnapshot? {
        if (primary == null) return secondary
        if (secondary == null) return primary
        return SystemNetworkSnapshot(
            ssid = primary.ssid.ifBlank { secondary.ssid },
            bssid = normalizeBssid(primary.bssid).ifBlank { normalizeBssid(secondary.bssid) },
            rssiDbm = primary.rssiDbm.takeIf { it in -105..-10 } ?: secondary.rssiDbm,
            frequencyMhz = primary.frequencyMhz.takeIf { it > 0 } ?: secondary.frequencyMhz,
            source = if (normalizeBssid(primary.bssid).isNotBlank()) primary.source else secondary.source,
            observedAtMs = maxOf(primary.observedAtMs, secondary.observedAtMs)
        )
    }

    @SuppressLint("MissingPermission")
    private fun readSystemNetworkSnapshot(
        appContext: Context,
        wifiManager: WifiManager,
        cm: ConnectivityManager?
    ): SystemNetworkSnapshot? {
        val info = resolveActiveWifiInfo(appContext, wifiManager)
        val infoSsid = normalizeSsid(info?.ssid)
        val infoBssid = normalizeBssid(info?.bssid)
        val infoRssi = info?.rssi?.takeIf { it in -105..-10 } ?: 0
        val infoFreq = info?.frequency?.takeIf { it > 0 } ?: 0

        val session = runCatching {
            KartiApplication.fromOrNull(appContext)?.networkSessionRepository?.currentSession?.value
        }.getOrNull()
        val sessionSsid = if (session != null && session.isWifiConnected && !session.isSsidMissing) {
            normalizeSsid(session.ssid)
        } else {
            ""
        }
        val sessionBssid = if (session != null && session.isWifiConnected) {
            normalizeBssid(session.bssid)
        } else {
            ""
        }

        val finalSsid = infoSsid.ifBlank { sessionSsid }
        val finalBssid = infoBssid.ifBlank { sessionBssid }
        if (finalSsid.isBlank() && finalBssid.isBlank()) return null

        return SystemNetworkSnapshot(
            ssid = finalSsid,
            bssid = finalBssid,
            rssiDbm = infoRssi,
            frequencyMhz = infoFreq,
            source = if (infoBssid.isNotBlank()) "WIFI_INFO" else "NETWORK_SESSION",
            observedAtMs = System.currentTimeMillis()
        )
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun switchViaLegacyWifiConfiguration(
        wifiManager: WifiManager,
        targetAp: AccessPointCandidate
    ): Boolean {
        val quotedSsid = "\"${targetAp.ssid}\""
        val configured = runCatching { wifiManager.configuredNetworks }.getOrNull().orEmpty()
        val existing = configured.firstOrNull { normalizeSsid(it.SSID) == targetAp.ssid }

        val targetNetId = if (existing != null) {
            existing.BSSID = targetAp.bssid
            wifiManager.updateNetwork(existing)
            existing.networkId
        } else if (targetAp.isOpenNetwork) {
            val newCfg = android.net.wifi.WifiConfiguration().apply {
                SSID = quotedSsid
                BSSID = targetAp.bssid
                allowedKeyManagement.set(android.net.wifi.WifiConfiguration.KeyMgmt.NONE)
            }
            wifiManager.addNetwork(newCfg)
        } else {
            return false
        }

        if (targetNetId == -1) return false
        wifiManager.disconnect()
        val enabled = wifiManager.enableNetwork(targetNetId, true)
        wifiManager.reconnect()
        return enabled
    }

    private sealed interface SpecifierOutcome {
        data class Available(
            val network: Network,
            val callback: ConnectivityManager.NetworkCallback
        ) : SpecifierOutcome
        data object Unavailable : SpecifierOutcome
        data object Timeout : SpecifierOutcome
    }

    private fun releaseSpecifierCallback(
        cm: ConnectivityManager,
        callback: ConnectivityManager.NetworkCallback
    ) {
        runCatching { cm.unregisterNetworkCallback(callback) }
        if (activeSpecifierCallback === callback) {
            activeSpecifierCallback = null
        }
    }

    private suspend fun requestSpecificApViaNetworkSpecifier(
        cm: ConnectivityManager,
        ssid: String,
        bssidMac: MacAddress
    ): SpecifierOutcome {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return SpecifierOutcome.Unavailable

        activeSpecifierCallback?.let { oldCb ->
            runCatching { cm.unregisterNetworkCallback(oldCb) }
            activeSpecifierCallback = null
        }

        val specifier = WifiNetworkSpecifier.Builder()
            .setSsid(ssid)
            .setBssid(bssidMac)
            .build()

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()

        val outcome = withTimeoutOrNull(SPECIFIER_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                val callback = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        if (cont.isActive) {
                            cont.resume(SpecifierOutcome.Available(network, this))
                        }
                    }

                    override fun onUnavailable() {
                        runCatching { cm.unregisterNetworkCallback(this) }
                        if (activeSpecifierCallback === this) {
                            activeSpecifierCallback = null
                        }
                        if (cont.isActive) {
                            cont.resume(SpecifierOutcome.Unavailable)
                        }
                    }

                    override fun onLost(network: Network) {
                        if (activeSpecifierCallback === this) {
                            activeSpecifierCallback = null
                        }
                    }
                }
                activeSpecifierCallback = callback
                runCatching {
                    cm.requestNetwork(request, callback)
                }.onFailure {
                    if (activeSpecifierCallback === callback) {
                        activeSpecifierCallback = null
                    }
                    if (cont.isActive) {
                        cont.resume(SpecifierOutcome.Unavailable)
                    }
                }
            }
        }

        if (outcome == null) {
            activeSpecifierCallback?.let { stale ->
                releaseSpecifierCallback(cm, stale)
            }
            return SpecifierOutcome.Timeout
        }
        return outcome
    }

    @SuppressLint("MissingPermission")
    private fun resolveActiveWifiInfo(context: Context, wifiManager: WifiManager): WifiInfo? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val activeNetwork = WifiPortalHelper.findWifiNetwork(context) ?: cm.activeNetwork
            val caps = activeNetwork?.let { cm.getNetworkCapabilities(it) }
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                val transportWifi = caps.transportInfo as? WifiInfo
                if (transportWifi != null && normalizeSsid(transportWifi.ssid).isNotBlank()) {
                    return transportWifi
                }
            }
        }
        @Suppress("DEPRECATION")
        val legacyInfo = runCatching { wifiManager.connectionInfo }.getOrNull() ?: return null
        return if (legacyInfo.networkId != -1 || normalizeSsid(legacyInfo.ssid).isNotBlank()) {
            legacyInfo
        } else {
            null
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun performFreshWifiScan(
        context: Context,
        wifiManager: WifiManager
    ): List<ScanResult> {
        val scanSignal = CompletableDeferred<Boolean>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action == WifiManager.SCAN_RESULTS_AVAILABLE_ACTION) {
                    val updated = intent.getBooleanExtra(WifiManager.EXTRA_RESULTS_UPDATED, false)
                    scanSignal.complete(updated)
                }
            }
        }

        val filter = IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
        val registered = runCatching {
            ContextCompat.registerReceiver(
                context,
                receiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED
            )
            true
        }.getOrDefault(false)

        return try {
            @Suppress("DEPRECATION")
            val started = runCatching { wifiManager.startScan() }.getOrDefault(false)
            if (started) {
                withTimeoutOrNull(SCAN_TIMEOUT_MS) { scanSignal.await() }
            } else {
                withTimeoutOrNull(600L) { scanSignal.await() }
            }
            @Suppress("DEPRECATION")
            runCatching { wifiManager.scanResults }.getOrNull().orEmpty()
        } finally {
            if (registered) {
                runCatching { context.unregisterReceiver(receiver) }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun toCandidateOrNull(result: ScanResult): AccessPointCandidate? {
        val rawSsid = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val bytesStr = result.wifiSsid?.bytes
                ?.takeIf { it.isNotEmpty() }
                ?.toString(Charsets.UTF_8)
            bytesStr ?: result.wifiSsid?.toString() ?: result.SSID
        } else {
            result.SSID
        }
        val ssid = normalizeSsid(rawSsid)
        val bssid = normalizeBssid(result.BSSID)
        if (ssid.isBlank() || bssid.isBlank()) return null

        val rssi = result.level.coerceIn(-105, -10)
        val pct = rssiToPercent(rssi)
        val caps = result.capabilities.orEmpty()
        return AccessPointCandidate(
            ssid = ssid,
            bssid = bssid,
            rssiDbm = rssi,
            signalPercent = pct,
            bars = percentToBars(pct),
            qualityLabel = percentToQualityLabel(pct),
            frequencyMhz = result.frequency,
            bandLabel = resolveBandLabel(result.frequency, ssid),
            isOpenNetwork = isOpenCapabilities(caps),
            capabilities = caps
        )
    }
}
