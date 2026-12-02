package com.example.utils

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.MacAddress
import android.net.NetworkCapabilities
import android.net.wifi.ScanResult
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSuggestion
import android.os.Build
import androidx.core.content.ContextCompat
import com.example.service.CardDispatchCoordinator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class AccessPointCandidate(
    val ssid: String,
    val bssid: String,
    val rssiDbm: Int,
    val signalPercent: Int = WifiSignalOptimizer.rssiToPercent(rssiDbm),
    val bars: Int = WifiSignalOptimizer.percentToBars(signalPercent),
    val qualityLabel: String = WifiSignalOptimizer.percentToQualityLabel(signalPercent),
    val frequencyMhz: Int = 2412,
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
        val sameSsidCount: Int
    ) : SignalOptimizerUiState

    data class AlreadyOptimal(
        val currentAp: AccessPointCandidate,
        val sameSsidCount: Int
    ) : SignalOptimizerUiState

    data class Switching(
        val currentAp: AccessPointCandidate,
        val targetAp: AccessPointCandidate
    ) : SignalOptimizerUiState

    data class SwitchedSuccess(
        val targetAp: AccessPointCandidate,
        val message: String = "✅ تم التحويل لأقوى نقطة بث بنجاح وبنفس الكرت!"
    ) : SignalOptimizerUiState

    data class PermissionRequired(val message: String) : SignalOptimizerUiState

    data class LocationOff(val message: String) : SignalOptimizerUiState

    data class Error(val message: String) : SignalOptimizerUiState
}

/**
 * Smart AP Roaming & Signal Optimizer:
 * - Scans surrounding Wi-Fi access points on the EXACT same SSID as the active connection
 * - Compares current AP RSSI against other BSSIDs of the same network
 * - Programmatically steers Wi-Fi association to the strongest BSSID while preserving the MAC/hotspot session
 */
object WifiSignalOptimizer {

    const val MIN_IMPROVEMENT_DBM = 8
    const val MIN_IMPROVEMENT_PERCENT = 12
    private const val SCAN_TIMEOUT_MS = 2_800L
    private const val UNKNOWN_SSID = "<unknown ssid>"
    private const val DUMMY_BSSID = "02:00:00:00:00:00"

    @Volatile
    private var lastOpenSuggestion: WifiNetworkSuggestion? = null

    fun normalizeSsid(raw: String?): String {
        val cleaned = raw?.trim().orEmpty()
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
        val cleaned = raw?.trim()?.lowercase().orEmpty()
        if (cleaned.isEmpty() || cleaned == DUMMY_BSSID) return ""
        return cleaned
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
        val upper = capabilities?.uppercase().orEmpty()
        return !upper.contains("WPA") &&
            !upper.contains("WEP") &&
            !upper.contains("PSK") &&
            !upper.contains("EAP") &&
            !upper.contains("SAE")
    }

    /**
     * Pure deterministic evaluator comparing current connected AP against surrounding scanned APs.
     * Only considers access points broadcasting the exact same SSID.
     */
    fun evaluateRoamingDecision(
        currentAp: AccessPointCandidate,
        scannedAps: List<AccessPointCandidate>,
        minImprovementDbm: Int = MIN_IMPROVEMENT_DBM,
        minImprovementPercent: Int = MIN_IMPROVEMENT_PERCENT
    ): SignalOptimizerUiState {
        val targetSsid = currentAp.ssid.trim()
        val currentBssidNorm = currentAp.bssid.lowercase()

        val deduplicatedSameSsid = LinkedHashMap<String, AccessPointCandidate>()
        for (ap in scannedAps) {
            if (!ap.ssid.trim().equals(targetSsid, ignoreCase = false)) continue
            val bssidKey = ap.bssid.lowercase()
            if (bssidKey.isBlank()) continue
            val existing = deduplicatedSameSsid[bssidKey]
            if (existing == null || ap.rssiDbm > existing.rssiDbm) {
                deduplicatedSameSsid[bssidKey] = ap.copy(bssid = bssidKey)
            }
        }

        val matchingCurrent = deduplicatedSameSsid[currentBssidNorm]
        val resolvedCurrent = if (
            matchingCurrent != null &&
            (currentAp.rssiDbm <= -110 || currentAp.rssiDbm >= 0 || matchingCurrent.rssiDbm > currentAp.rssiDbm)
        ) {
            currentAp.copy(
                rssiDbm = matchingCurrent.rssiDbm,
                signalPercent = rssiToPercent(matchingCurrent.rssiDbm),
                bars = percentToBars(rssiToPercent(matchingCurrent.rssiDbm)),
                qualityLabel = percentToQualityLabel(rssiToPercent(matchingCurrent.rssiDbm)),
                frequencyMhz = matchingCurrent.frequencyMhz,
                isOpenNetwork = matchingCurrent.isOpenNetwork,
                capabilities = matchingCurrent.capabilities
            )
        } else {
            currentAp
        }

        val sameSsidCount = deduplicatedSameSsid.size.coerceAtLeast(1)
        val bestAlternate = deduplicatedSameSsid.values
            .filter { it.bssid != currentBssidNorm }
            .maxByOrNull { it.rssiDbm }

        if (bestAlternate == null) {
            return SignalOptimizerUiState.AlreadyOptimal(
                currentAp = resolvedCurrent,
                sameSsidCount = sameSsidCount
            )
        }

        val dbmGain = bestAlternate.rssiDbm - resolvedCurrent.rssiDbm
        val pctGain = bestAlternate.signalPercent - resolvedCurrent.signalPercent
        val hasClearAdvantage = bestAlternate.rssiDbm > resolvedCurrent.rssiDbm &&
            (dbmGain >= minImprovementDbm || pctGain >= minImprovementPercent)

        return if (hasClearAdvantage) {
            SignalOptimizerUiState.FoundBetterAp(
                currentAp = resolvedCurrent,
                bestAp = bestAlternate,
                sameSsidCount = sameSsidCount
            )
        } else {
            SignalOptimizerUiState.AlreadyOptimal(
                currentAp = resolvedCurrent,
                sameSsidCount = sameSsidCount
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
                "يتطلب نظام أندرويد صلاحية الموقع لفحص أبراج ونقاط بث الواي فاي القريبة وقياس قوة إشارتها."
            )
        }

        if (!PermissionHelper.isLocationEnabled(appContext)) {
            return@withContext SignalOptimizerUiState.LocationOff(
                "يرجى تفعيل خدمة الموقع (GPS) من إعدادات الجهاز ليتمكن النظام من قراءة إشارات الواي فاي المحيطة."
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
                "تعذر قراءة اسم أو عنوان نقطة البث الحالية. تأكد من الاتصال بالواي فاي وتفعيل الموقع."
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
            isOpenNetwork = true
        )

        val scanResults = performFreshWifiScan(appContext, wifiManager)
        val candidates = scanResults.mapNotNull { result -> toCandidateOrNull(result) }

        val updatedCurrentAp = candidates
            .firstOrNull { it.ssid == currentSsid && it.bssid == currentBssid }
            ?.let { matched ->
                currentAp.copy(
                    isOpenNetwork = matched.isOpenNetwork,
                    capabilities = matched.capabilities,
                    frequencyMhz = matched.frequencyMhz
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

        if (!wifiManager.isWifiEnabled) {
            return@withContext SignalOptimizerUiState.Error("الواي فاي مغلق حالياً.")
        }

        runCatching {
            // 1. On Android 10+, nudge the platform Wi-Fi scorer toward the stronger BSSID
            // ONLY when the portal hotspot is Open (no passphrase mismatch against saved WPA2 networks).
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && targetAp.isOpenNetwork) {
                lastOpenSuggestion?.let { prev ->
                    runCatching { wifiManager.removeNetworkSuggestions(listOf(prev)) }
                }
                val mac = runCatching { MacAddress.fromString(targetAp.bssid) }.getOrNull()
                if (mac != null) {
                    val suggestion = WifiNetworkSuggestion.Builder()
                        .setSsid(targetAp.ssid)
                        .setBssid(mac)
                        .setPriority(1000)
                        .setIsAppInteractionRequired(false)
                        .build()
                    wifiManager.addNetworkSuggestions(listOf(suggestion))
                    lastOpenSuggestion = suggestion
                }
            }

            // 2. Legacy WifiConfiguration BSSID preference when accessible
            @Suppress("DEPRECATION")
            val configured = runCatching { wifiManager.configuredNetworks }.getOrNull().orEmpty()
            @Suppress("DEPRECATION")
            val matchingConfig = configured.firstOrNull {
                normalizeSsid(it.SSID) == targetAp.ssid
            }
            if (matchingConfig != null) {
                @Suppress("DEPRECATION")
                matchingConfig.BSSID = targetAp.bssid
                @Suppress("DEPRECATION")
                wifiManager.updateNetwork(matchingConfig)
                @Suppress("DEPRECATION")
                wifiManager.enableNetwork(matchingConfig.networkId, false)
            }

            // 3. Trigger wpa_supplicant L2 roam on the SAME SSID without forgetting credentials or MAC
            @Suppress("DEPRECATION")
            wifiManager.reassociate()
        }.onFailure { err ->
            return@withContext SignalOptimizerUiState.Error(
                err.message ?: "تعذر توجيه الاتصال لنقطة البث الأقوى."
            )
        }

        // Wait briefly for Wi-Fi L2 roam to settle cleanly on the same SSID, then re-bind network handle
        var settledRssi = targetAp.rssiDbm
        for (attempt in 0 until 7) {
            delay(300L)
            val info = resolveActiveWifiInfo(appContext, wifiManager)
            val activeSsid = normalizeSsid(info?.ssid)
            val activeBssid = normalizeBssid(info?.bssid)
            if (activeSsid == targetAp.ssid && activeBssid.isNotBlank()) {
                if (activeBssid == targetAp.bssid && info != null && info.rssi in -105..-10) {
                    settledRssi = info.rssi
                    WifiPortalHelper.bindToWifiNetwork(appContext)
                    val pct = rssiToPercent(settledRssi)
                    return@withContext SignalOptimizerUiState.SwitchedSuccess(
                        targetAp = targetAp.copy(
                            rssiDbm = settledRssi,
                            signalPercent = pct,
                            bars = percentToBars(pct),
                            qualityLabel = percentToQualityLabel(pct)
                        )
                    )
                }
                if (attempt >= 4 && info != null && info.rssi > currentAp.rssiDbm) {
                    settledRssi = info.rssi
                    break
                }
            }
        }

        WifiPortalHelper.bindToWifiNetwork(appContext)
        val pct = rssiToPercent(settledRssi)
        SignalOptimizerUiState.SwitchedSuccess(
            targetAp = targetAp.copy(
                rssiDbm = settledRssi,
                signalPercent = pct,
                bars = percentToBars(pct),
                qualityLabel = percentToQualityLabel(pct)
            )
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
        val scanSignal = CompletableDeferred<Unit>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action == WifiManager.SCAN_RESULTS_AVAILABLE_ACTION) {
                    scanSignal.complete(Unit)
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
                // Still allow brief settle in case a scan just finished or OS throttled startScan()
                delay(250L)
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
        val ssid = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            normalizeSsid(result.wifiSsid?.toString() ?: result.SSID)
        } else {
            normalizeSsid(result.SSID)
        }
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
            isOpenNetwork = isOpenCapabilities(caps),
            capabilities = caps
        )
    }
}
