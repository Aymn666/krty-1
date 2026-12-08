package com.example.data.local

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import com.example.BuildConfig
import com.example.KartiApplication
import com.example.utils.WifiPortalHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Locale

data class LastProviderCard(
    val code: String,
    val ssid: String = "",
    val time: Long = 0L,
    val providerKey: String = ""
)

/**
 * Single source of truth for storing and retrieving the last successfully used card code
 * per unified Wi-Fi network provider.
 *
 * Uses applicationContext + SharedPreferences("karti_bubble_fast_prefs") with independent flat keys:
 * - last_card_code_<PROVIDER>
 * - last_card_ssid_<PROVIDER>
 * - last_card_time_<PROVIDER>
 */
object LastCardByProviderStore {

    const val PREFS_NAME = "karti_bubble_fast_prefs"
    private const val KEY_CODE_PREFIX = "last_card_code_"
    private const val KEY_SSID_PREFIX = "last_card_ssid_"
    private const val KEY_TIME_PREFIX = "last_card_time_"
    private const val LEGACY_JSON_KEY = "last_card_by_provider"
    private const val UNKNOWN_SSID = "<unknown ssid>"
    private const val LOG_TAG = "LAST_CARD"

    private val lock = Any()
    private val _updatesFlow = MutableStateFlow(0L)
    val updatesFlow: StateFlow<Long> = _updatesFlow.asStateFlow()

    @Volatile
    private var prefsListenerRegistered = false

    // Strong reference so SharedPreferences does not garbage-collect the listener.
    private val prefsChangeListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null ||
                key.startsWith(KEY_CODE_PREFIX) ||
                key.startsWith(KEY_SSID_PREFIX) ||
                key.startsWith(KEY_TIME_PREFIX) ||
                key == LEGACY_JSON_KEY
            ) {
                bumpVersion()
            }
        }

    fun codeKey(providerKey: String): String =
        "${KEY_CODE_PREFIX}${providerKey.trim().uppercase(Locale.ROOT)}"

    fun ssidKey(providerKey: String): String =
        "${KEY_SSID_PREFIX}${providerKey.trim().uppercase(Locale.ROOT)}"

    fun timeKey(providerKey: String): String =
        "${KEY_TIME_PREFIX}${providerKey.trim().uppercase(Locale.ROOT)}"

    fun ensureListenerRegistered(context: Context) {
        if (prefsListenerRegistered) return
        synchronized(lock) {
            if (prefsListenerRegistered) return
            runCatching {
                prefs(context).registerOnSharedPreferenceChangeListener(prefsChangeListener)
                prefsListenerRegistered = true
            }
        }
    }

    fun getProviderKey(ssid: String?): String {
        val cleaned = cleanRawSsid(ssid)
        if (cleaned.isBlank()) return ""

        // Step 1: Remove directional marks & separators BEFORE any splitting or matching.
        val compact = cleaned
            .uppercase(Locale.ROOT)
            .trim()
            .replace(Regex("[\\u200E\\u200F\\u202A-\\u202E\\u200B\\uFEFF]"), "")
            .replace(Regex("[\\s.#_\\-]+"), "")

        // Step 2: Check provider root keywords on the compacted string.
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

    fun maskCardCode(code: String): String {
        val clean = code.trim()
        return if (clean.length >= 6) {
            "${clean.take(4)}••${clean.takeLast(2)}"
        } else {
            clean
        }
    }

    /**
     * Synchronously commits the last confirmed card for a provider in SharedPreferences.
     * Never saves empty/unknown SSIDs or blank codes.
     */
    fun saveSuccessfulCard(
        context: Context,
        ssid: String,
        cardCode: String,
        time: Long = System.currentTimeMillis()
    ): Boolean {
        val appContext = context.applicationContext
        ensureListenerRegistered(appContext)

        val cleanSsid = cleanRawSsid(ssid)
        val cleanCode = cardCode.trim()
        val providerKey = getProviderKey(cleanSsid)

        if (cleanSsid.isBlank() ||
            cleanSsid.equals(UNKNOWN_SSID, ignoreCase = true) ||
            cleanCode.isBlank() ||
            providerKey.isBlank()
        ) {
            debugLog(
                "saveSkipped ssid='$cleanSsid' providerKey='$providerKey' codeBlank=${cleanCode.isBlank()}"
            )
            return false
        }

        val committed = synchronized(lock) {
            runCatching {
                prefs(appContext)
                    .edit()
                    .putString(codeKey(providerKey), cleanCode)
                    .putString(ssidKey(providerKey), cleanSsid)
                    .putLong(timeKey(providerKey), time)
                    .commit()
            }.getOrDefault(false)
        }

        if (committed) {
            bumpVersion()
        }

        debugLog(
            "saveResult providerKey=$providerKey ssid='$cleanSsid' masked=${maskCardCode(cleanCode)} committed=$committed"
        )
        return committed
    }

    fun getLastCard(context: Context, ssid: String): LastProviderCard? {
        val appContext = context.applicationContext
        ensureListenerRegistered(appContext)

        val cleanSsid = cleanRawSsid(ssid)
        val providerKey = getProviderKey(cleanSsid)
        debugLog("getLastCard ssid='$cleanSsid' providerKey='$providerKey'")
        if (providerKey.isBlank()) return null

        return getLastCardByProvider(appContext, providerKey)
    }

    fun getLastCardByProvider(context: Context, providerKey: String): LastProviderCard? {
        val appContext = context.applicationContext
        ensureListenerRegistered(appContext)

        val normalizedKey = providerKey.trim().uppercase(Locale.ROOT)
        if (normalizedKey.isBlank()) {
            debugLog("readSkipped reason=blank_provider_key")
            return null
        }

        val sp = prefs(appContext)

        // 1. Direct flat key read
        val directCode = sp.getString(codeKey(normalizedKey), null)?.trim().orEmpty()
        if (directCode.isNotBlank()) {
            val savedSsid = sp.getString(ssidKey(normalizedKey), null)?.trim().orEmpty()
            val savedTime = sp.getLong(timeKey(normalizedKey), 0L)
            debugLog(
                "readHit source=flat_exact providerKey=$normalizedKey ssid='$savedSsid' masked=${maskCardCode(directCode)}"
            )
            return LastProviderCard(
                code = directCode,
                ssid = savedSsid,
                time = savedTime,
                providerKey = normalizedKey
            )
        }

        // 2. Flexible scan across flat keys (e.g. non-standard custom provider substrings)
        if (normalizedKey.length >= 3) {
            val flexibleMatch = runCatching {
                sp.all.entries
                    .asSequence()
                    .filter { (k, v) -> k.startsWith(KEY_CODE_PREFIX) && v is String && v.isNotBlank() }
                    .mapNotNull { (k, v) ->
                        val savedKey = k.removePrefix(KEY_CODE_PREFIX).trim().uppercase(Locale.ROOT)
                        val code = (v as String).trim()
                        if (savedKey.length >= 3 &&
                            (normalizedKey.contains(savedKey) || savedKey.contains(normalizedKey))
                        ) {
                            LastProviderCard(
                                code = code,
                                ssid = sp.getString(ssidKey(savedKey), null)?.trim().orEmpty(),
                                time = sp.getLong(timeKey(savedKey), 0L),
                                providerKey = savedKey
                            )
                        } else {
                            null
                        }
                    }
                    .maxByOrNull { it.time }
            }.getOrNull()

            if (flexibleMatch != null) {
                debugLog(
                    "readHit source=flat_flex queryKey=$normalizedKey matchedKey=${flexibleMatch.providerKey} masked=${maskCardCode(flexibleMatch.code)}"
                )
                return flexibleMatch
            }
        }

        // 3. One-time migration from legacy JSON key if present
        val migratedLegacy = tryMigrateLegacyJsonEntry(appContext, sp, normalizedKey)
        if (migratedLegacy != null) {
            debugLog(
                "readHit source=legacy_json_migrated providerKey=$normalizedKey masked=${maskCardCode(migratedLegacy.code)}"
            )
            return migratedLegacy
        }

        debugLog("readMiss source=prefs providerKey=$normalizedKey")
        return null
    }

    /**
     * Fallback lookup in Room for confirmed/submitted cards (`isAutoSubmitted == true`, ordered by scannedAt DESC).
     * Migrates a matching record once into SharedPreferences flat keys.
     */
    suspend fun findRoomFallbackAndMigrate(
        context: Context,
        ssidOrProvider: String
    ): LastProviderCard? {
        val appContext = context.applicationContext
        val targetKey = getProviderKey(ssidOrProvider).ifBlank {
            ssidOrProvider.trim().uppercase(Locale.ROOT)
        }
        if (targetKey.isBlank()) return null

        // Re-check prefs synchronously first
        getLastCardByProvider(appContext, targetKey)?.let { return it }

        val app = appContext as? KartiApplication ?: return null
        val submittedCards = withContext(Dispatchers.IO) {
            runCatching { app.cardHistoryRepository.getSubmittedCardsOrdered() }
                .getOrDefault(emptyList())
        }

        val matchingRecord = submittedCards.firstOrNull { record ->
            val cleanCode = record.cardCode.trim()
            val cleanNet = cleanRawSsid(record.networkName)
            cleanCode.isNotBlank() &&
                cleanNet.isNotBlank() &&
                getProviderKey(cleanNet) == targetKey
        } ?: return null

        val cleanNet = cleanRawSsid(matchingRecord.networkName)
        val cleanCode = matchingRecord.cardCode.trim()
        saveSuccessfulCard(
            context = appContext,
            ssid = cleanNet,
            cardCode = cleanCode,
            time = matchingRecord.scannedAt
        )
        debugLog(
            "roomFallbackMigrated providerKey=$targetKey roomSsid='$cleanNet' masked=${maskCardCode(cleanCode)}"
        )

        return LastProviderCard(
            code = cleanCode,
            ssid = cleanNet,
            time = matchingRecord.scannedAt,
            providerKey = targetKey
        )
    }

    fun hasActiveWifiTransport(context: Context): Boolean {
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        @Suppress("DEPRECATION")
        return runCatching {
            cm.allNetworks.any { network ->
                cm.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            }
        }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    fun resolveCurrentWifiSsid(context: Context): String {
        val appContext = context.applicationContext
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val targetNetwork = WifiPortalHelper.findWifiNetwork(appContext) ?: cm.activeNetwork
            val caps = targetNetwork?.let { runCatching { cm.getNetworkCapabilities(it) }.getOrNull() }
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                val wifiInfo = caps.transportInfo as? WifiInfo
                val cleaned = cleanRawSsid(wifiInfo?.ssid)
                if (cleaned.isNotBlank()) return cleaned
            }
        }

        val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        if (wifiManager != null) {
            @Suppress("DEPRECATION")
            val info = runCatching { wifiManager.connectionInfo }.getOrNull()
            if (info != null && info.networkId != -1) {
                val cleaned = cleanRawSsid(info.ssid)
                if (cleaned.isNotBlank()) return cleaned
            }
            @Suppress("DEPRECATION")
            val fallbackCleaned = cleanRawSsid(info?.ssid)
            if (fallbackCleaned.isNotBlank()) return fallbackCleaned
        }

        return ""
    }

    fun resolveBestNetworkSsid(context: Context, vararg candidates: String?): String {
        val live = resolveCurrentWifiSsid(context)
        if (live.isNotBlank()) return live
        for (candidate in candidates) {
            val cleaned = cleanRawSsid(candidate)
            if (cleaned.isNotBlank()) return cleaned
        }
        return ""
    }

    fun cleanRawSsid(raw: String?): String {
        var cleaned = raw
            ?.replace(Regex("[\\u200E\\u200F\\u202A-\\u202E\\u200B\\uFEFF]"), "")
            ?.trim()
            .orEmpty()
        if (cleaned.length >= 2 && cleaned.startsWith("\"") && cleaned.endsWith("\"")) {
            cleaned = cleaned.substring(1, cleaned.length - 1).trim()
        }
        if (cleaned.isBlank() ||
            cleaned.equals(UNKNOWN_SSID, ignoreCase = true) ||
            cleaned.equals("شبكة غير معروفة", ignoreCase = true)
        ) {
            return ""
        }
        return cleaned
    }

    private fun tryMigrateLegacyJsonEntry(
        appContext: Context,
        sp: SharedPreferences,
        targetKey: String
    ): LastProviderCard? {
        val rawJson = sp.getString(LEGACY_JSON_KEY, null).orEmpty()
        if (rawJson.isBlank()) return null

        val match = runCatching {
            val root = JSONObject(rawJson)
            val keys = root.keys()
            var best: LastProviderCard? = null
            while (keys.hasNext()) {
                val rawKey = keys.next()
                val obj = root.optJSONObject(rawKey) ?: continue
                val code = obj.optString("code", "").trim()
                val rawSsid = cleanRawSsid(obj.optString("ssid", ""))
                val time = obj.optLong("time", 0L)
                val resolvedKey = getProviderKey(rawSsid).ifBlank { rawKey.trim().uppercase(Locale.ROOT) }
                if (code.isNotBlank() && resolvedKey == targetKey) {
                    best = LastProviderCard(
                        code = code,
                        ssid = rawSsid.ifBlank { targetKey },
                        time = time,
                        providerKey = targetKey
                    )
                    break
                }
            }
            best
        }.getOrNull() ?: return null

        saveSuccessfulCard(
            context = appContext,
            ssid = match.ssid.ifBlank { targetKey },
            cardCode = match.code,
            time = match.time.takeIf { it > 0L } ?: System.currentTimeMillis()
        )
        return match
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun bumpVersion() {
        _updatesFlow.value = _updatesFlow.value + 1L
    }

    private fun debugLog(message: String) {
        if (BuildConfig.DEBUG) {
            runCatching { Log.d(LOG_TAG, message) }
        }
    }
}
