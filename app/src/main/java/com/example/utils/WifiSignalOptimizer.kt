package com.example.utils

import android.annotation.SuppressLint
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
import androidx.core.content.ContextCompat
import com.example.service.CardDispatchCoordinator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
}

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
        val targetAp: AccessPointCandidate
    ) : SignalOptimizerUiState

    data class SwitchedSuccess(
        val targetAp: AccessPointCandidate,
        val message: String = "✅ تم التحويل لأقوى نقطة بث لنفس الشبكة دون انقطاع الكرت!"
    ) : SignalOptimizerUiState

    data class SystemApprovalRequired(
        val targetAp: AccessPointCandidate,
        val message: String = "يرجى الموافقة على الاتصال بالنقطة الأقوى من حوار النظام"
    ) : SignalOptimizerUiState

    data class PermissionRequired(val message: String) : SignalOptimizerUiState

    data class LocationOff(
        val message: String = "يرجى تفعيل الموقع مؤقتاً لتمكين البحث عن أفضل إشارة"
    ) : SignalOptimizerUiState

    data class Error(val message: String) : SignalOptimizerUiState
}

/**
 * Smart AP Roaming & Signal Optimizer:
 * - Forces a fresh active Wi-Fi scan (startScan + SCAN_RESULTS_AVAILABLE_ACTION BroadcastReceiver)
 * - Filters surrounding APs sharing the same network provider root name (e.g. FADHA.NET_40,
 *   FADHA.NET_40 5G, #_FADHAA.NET_91 5G, Fadhaa-st2)
 * - Extracts full SSID, BSSID, RSSI dBm, percentage, and frequency band (2.4G / 5G)
 * - Programmatically switches to the stronger AP via WifiNetworkSpecifier / WifiConfiguration
 */
object WifiSignalOptimizer {

    const val MIN_IMPROVEMENT_DBM = 10
    private const val SCAN_TIMEOUT_MS = 4_000L
    private const val SPECIFIER_TIMEOUT_MS = 15_000L
    private const val UNKNOWN_SSID = "<unknown ssid>"
    private const val DUMMY_BSSID = "02:00:00:00:00:00"

    private val genericProviderTokens = setOf(
        "net", "wifi", "wlan", "hotspot", "network", "internet", "free", "guest",
        "ap", "st", "5g", "2g", "24g", "4g", "ghz", "mhz", "nt",
        "نت", "شبكة", "واي", "فاي", "انترنت", "الإنترنت", "الانترنت", "مجاناً", "مجاني"
    )

    @Volatile
    private var lastOpenSuggestion: WifiNetworkSuggestion? = null

    @Volatile
    private var activeSpecifierCallback: ConnectivityManager.NetworkCallback? = null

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

        // Split on any non-letter separator (also separates letter-digit boundaries like st2 -> st)
        val rawLetterChunks = Regex("""[a-z\u0600-\u06FF]+""")
            .findAll(normalized)
            .map { it.value }
            .toList()

        val roots = mutableListOf<String>()
        for (chunk in rawLetterChunks) {
            if (chunk in genericProviderTokens) continue
            // Strip concatenated "net" suffix when part of brand token (e.g., "aqamarnet" -> "aqamar")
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
     * Determines whether two SSIDs belong to the same Wi-Fi hotspot provider
     * (e.g. "FADHA.NET_40", "FADHA.NET_40 5G", "#_FADHAA.NET_91 5G", "Fadhaa-st2").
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

        CardDispatchCoordinator.updateDetectedNetwork(appContext, currentSsid)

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

        val targetMac = runCatching { MacAddress.fromString(targetAp.bssid) }.getOrNull()

        // Pre-Q (Android 8/9): use WifiConfiguration with explicit SSID + BSSID
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val switchedLegacy = switchViaLegacyWifiConfiguration(wifiManager, targetAp)
            if (!switchedLegacy) {
                return@withContext SignalOptimizerUiState.Error("تعذر إعداد الاتصال بنقطة البث الجديدة.")
            }
            val settled = awaitSettledConnection(appContext, wifiManager, targetAp)
            WifiPortalHelper.bindToWifiNetwork(appContext)
            CardDispatchCoordinator.updateDetectedNetwork(appContext, targetAp.ssid)
            return@withContext SignalOptimizerUiState.SwitchedSuccess(targetAp = settled)
        }

        // Android 10+ (API 29+):
        // Step A: Disconnect temporarily then call ConnectivityManager.requestNetwork() with exact SSID + BSSID
        // via WifiNetworkSpecifier, then release the restricted NetworkRequest after association succeeds
        // so normal internet traffic resumes on the new tower.
        @Suppress("DEPRECATION")
        runCatching { wifiManager.disconnect() }
        delay(240L)

        if (cm != null && targetAp.isOpenNetwork && targetMac != null) {
            val specifierResult = requestSpecificApViaNetworkSpecifier(
                cm = cm,
                ssid = targetAp.ssid,
                bssidMac = targetMac
            )
            if (specifierResult is SpecifierOutcome.Available) {
                // Release the restricted WifiNetworkSpecifier request so normal Wi-Fi internet traffic
                // continues over the saved network associated with the new BSSID.
                releaseSpecifierCallback(cm, specifierResult.callback)
                runCatching { cm.bindProcessToNetwork(null) }
                delay(350L)

                val postReleaseInfo = resolveActiveWifiInfo(appContext, wifiManager)
                if (postReleaseInfo == null) {
                    @Suppress("DEPRECATION")
                    runCatching { wifiManager.reconnect() }
                }

                val settled = awaitSettledConnection(appContext, wifiManager, targetAp)
                WifiPortalHelper.bindToWifiNetwork(appContext)
                CardDispatchCoordinator.updateDetectedNetwork(appContext, targetAp.ssid)
                return@withContext SignalOptimizerUiState.SwitchedSuccess(targetAp = settled)
            }
        }

        // Step B (Fallback): Use WifiNetworkSuggestion with exact SSID + BSSID so Android triggers
        // the system approval notification/dialog for switching to the suggested stronger tower.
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
            runCatching { wifiManager.addNetworkSuggestions(listOf(suggestion)) }
            lastOpenSuggestion = suggestion
        }

        @Suppress("DEPRECATION")
        runCatching { wifiManager.reconnect() }

        for (attempt in 0 until 6) {
            delay(320L)
            val info = resolveActiveWifiInfo(appContext, wifiManager)
            if (normalizeBssid(info?.bssid) == targetAp.bssid) {
                val settledRssi = info?.rssi?.takeIf { it in -105..-10 } ?: targetAp.rssiDbm
                val pct = rssiToPercent(settledRssi)
                WifiPortalHelper.bindToWifiNetwork(appContext)
                CardDispatchCoordinator.updateDetectedNetwork(appContext, targetAp.ssid)
                return@withContext SignalOptimizerUiState.SwitchedSuccess(
                    targetAp = targetAp.copy(
                        rssiDbm = settledRssi,
                        signalPercent = pct,
                        bars = percentToBars(pct),
                        qualityLabel = percentToQualityLabel(pct)
                    )
                )
            }
        }

        SignalOptimizerUiState.SystemApprovalRequired(
            targetAp = targetAp,
            message = "يرجى الموافقة على الاتصال بالنقطة الأقوى من حوار النظام"
        )
    }

    /**
     * Quick force-reconnection option: executes wifiManager.disconnect() + wifiManager.reconnect()
     * so Android's Wi-Fi stack re-evaluates surrounding APs and attaches to the strongest tower.
     */
    @SuppressLint("MissingPermission")
    suspend fun forceReconnectStrongest(context: Context): SignalOptimizerUiState = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return@withContext SignalOptimizerUiState.Error("تعذر الوصول لخدمة الواي فاي.")

        if (!wifiManager.isWifiEnabled) {
            return@withContext SignalOptimizerUiState.Error("الواي فاي مغلق حالياً. يرجى تشغيل الواي فاي أولاً.")
        }

        val previousSsid = normalizeSsid(resolveActiveWifiInfo(appContext, wifiManager)?.ssid)

        @Suppress("DEPRECATION")
        runCatching { wifiManager.disconnect() }
        delay(350L)
        @Suppress("DEPRECATION")
        runCatching { wifiManager.reconnect() }

        var settledInfo: WifiInfo? = null
        for (attempt in 0 until 15) {
            delay(300L)
            val info = resolveActiveWifiInfo(appContext, wifiManager)
            val ssid = normalizeSsid(info?.ssid)
            val bssid = normalizeBssid(info?.bssid)
            if (ssid.isNotBlank() && bssid.isNotBlank()) {
                settledInfo = info
                break
            }
        }

        if (settledInfo == null) {
            return@withContext SignalOptimizerUiState.Error(
                "جاري إعادة الاتصال بالشبكة وتقييم الإشارة... اضغط إعادة المحاولة بعد لحظات."
            )
        }

        val newSsid = normalizeSsid(settledInfo.ssid).ifBlank { previousSsid }
        val newBssid = normalizeBssid(settledInfo.bssid)
        val newRssi = settledInfo.rssi.takeIf { it in -105..-10 } ?: -70
        val newFreq = settledInfo.frequency.takeIf { it > 0 } ?: 2412
        val settledAp = AccessPointCandidate(
            ssid = newSsid,
            bssid = newBssid,
            rssiDbm = newRssi,
            signalPercent = rssiToPercent(newRssi),
            frequencyMhz = newFreq,
            bandLabel = resolveBandLabel(newFreq, newSsid),
            isOpenNetwork = true
        )

        WifiPortalHelper.bindToWifiNetwork(appContext)
        if (newSsid.isNotBlank()) {
            CardDispatchCoordinator.updateDetectedNetwork(appContext, newSsid)
        }

        SignalOptimizerUiState.SwitchedSuccess(
            targetAp = settledAp,
            message = "✅ تم إجبار الهاتف على إعادة الاتصال وتقييم أقوى إشارة (${settledAp.signalPercent}%)"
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
    private suspend fun awaitSettledConnection(
        appContext: Context,
        wifiManager: WifiManager,
        targetAp: AccessPointCandidate
    ): AccessPointCandidate {
        var settledRssi = targetAp.rssiDbm
        for (attempt in 0 until 7) {
            delay(300L)
            val info = resolveActiveWifiInfo(appContext, wifiManager)
            val activeSsid = normalizeSsid(info?.ssid)
            val activeBssid = normalizeBssid(info?.bssid)
            if (activeBssid == targetAp.bssid || activeSsid.equals(targetAp.ssid, ignoreCase = true)) {
                val measured = info?.rssi?.takeIf { it in -105..-10 }
                if (measured != null) {
                    settledRssi = measured
                }
                if (activeBssid == targetAp.bssid || attempt >= 3) break
            }
        }
        val pct = rssiToPercent(settledRssi)
        return targetAp.copy(
            rssiDbm = settledRssi,
            signalPercent = pct,
            bars = percentToBars(pct),
            qualityLabel = percentToQualityLabel(pct),
            bandLabel = resolveBandLabel(targetAp.frequencyMhz, targetAp.ssid)
        )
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
                // Even if OS scan throttle returns false on rapid consecutive clicks,
                // briefly await any in-flight scan broadcast before reading fresh hardware results.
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
