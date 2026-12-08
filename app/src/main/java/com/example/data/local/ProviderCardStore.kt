package com.example.data.local

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import com.example.utils.WifiPortalHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.util.Locale

data class ProviderCardEntry(
    val code: String,
    val ssid: String = "",
    val time: Long
)

/**
 * Synchronous + reactive SharedPreferences store (`karti_bubble_fast_prefs` -> `last_card_by_provider`)
 * mapping unified provider keys (e.g. "FADHA", "AQAMAR", "SPIDER", "ATAQ", "STEP", "AL_HADATH")
 * to `{ "code": "...", "ssid": "...", "time": ... }`.
 */
object ProviderCardStore {

    const val PREFS_NAME = "karti_bubble_fast_prefs"
    const val KEY_LAST_CARD_BY_PROVIDER = "last_card_by_provider"
    private const val UNKNOWN_SSID = "<unknown ssid>"

    private val lock = Any()

    @Volatile
    private var isInitialized = false

    private val _entriesFlow = MutableStateFlow<Map<String, ProviderCardEntry>>(emptyMap())

    fun entriesFlow(context: Context): StateFlow<Map<String, ProviderCardEntry>> {
        ensureLoaded(context)
        return _entriesFlow.asStateFlow()
    }

    fun getLastCardByProvider(context: Context): Map<String, ProviderCardEntry> {
        synchronized(lock) {
            return readMapFromPrefsLocked(context).also {
                _entriesFlow.value = it
                isInitialized = true
            }
        }
    }

    fun getProviderKey(ssid: String?): String {
        val cleanedRaw = cleanRawSsid(ssid)
        if (cleanedRaw.isBlank()) return ""

        // Step 1: clean & compact the entire SSID before any splitting or matching
        val compact = cleanedRaw
            .uppercase(Locale.ROOT)
            .trim()
            .replace(Regex("[\\u200E\\u200F\\u202A-\\u202E\\u200B\\uFEFF]"), "")
            .replace(Regex("[\\s.#_\\-]+"), "")

        // Step 2: check provider brand keywords on the compacted string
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
                .ifBlank { cleanedRaw.uppercase(Locale.ROOT).trim() }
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

    fun readLastCardForProvider(
        context: Context,
        providerKey: String
    ): ProviderCardEntry? {
        val cleanKey = providerKey.trim().uppercase(Locale.ROOT)
        if (cleanKey.isBlank()) return null
        val map = getLastCardByProvider(context)
        return findMatchingCard(map, cleanKey)
    }

    fun findMatchingCard(
        cardsByProvider: Map<String, ProviderCardEntry>,
        providerKey: String
    ): ProviderCardEntry? {
        val cleanKey = providerKey.trim().uppercase(Locale.ROOT)
        if (cleanKey.isBlank()) return null

        cardsByProvider[cleanKey]?.takeIf { it.code.isNotBlank() }?.let { return it }

        if (cleanKey.length < 2) return null
        return cardsByProvider.entries
            .filter { (savedKey, entry) ->
                val normSaved = savedKey.trim().uppercase(Locale.ROOT)
                entry.code.isNotBlank() &&
                    normSaved.length >= 2 &&
                    (cleanKey.contains(normSaved) || normSaved.contains(cleanKey))
            }
            .maxByOrNull { it.value.time }
            ?.value
    }

    fun saveCardForProvider(
        context: Context,
        providerKey: String,
        code: String,
        ssid: String = "",
        time: Long = System.currentTimeMillis()
    ) {
        val cleanKey = providerKey.trim().uppercase(Locale.ROOT)
        val cleanCode = code.trim()
        val cleanSsid = cleanRawSsid(ssid)
        if (cleanKey.isBlank() || cleanCode.isBlank()) return

        synchronized(lock) {
            val updated = readMapFromPrefsLocked(context).toMutableMap()
            updated[cleanKey] = ProviderCardEntry(
                code = cleanCode,
                ssid = cleanSsid,
                time = time
            )
            persistLocked(context, updated)
            _entriesFlow.value = updated.toMap()
            isInitialized = true
        }
    }

    fun saveLastCardForSsid(
        context: Context,
        ssid: String?,
        code: String,
        time: Long = System.currentTimeMillis()
    ) {
        val cleanCode = code.trim()
        val cleanSsid = cleanRawSsid(ssid)
        if (cleanCode.isBlank() || cleanSsid.isBlank()) return
        val providerKey = getProviderKey(cleanSsid)
        if (providerKey.isBlank()) return

        saveCardForProvider(
            context = context,
            providerKey = providerKey,
            code = cleanCode,
            ssid = cleanSsid,
            time = time
        )
    }

    fun recordSuccessfulLogin(
        context: Context,
        code: String,
        fallbackNetworkName: String = "",
        time: Long = System.currentTimeMillis()
    ) {
        val cleanCode = code.trim()
        if (cleanCode.isBlank()) return

        val liveSsid = resolveCurrentWifiSsid(context)
        val effectiveNetwork = liveSsid.ifBlank { cleanRawSsid(fallbackNetworkName) }
        if (effectiveNetwork.isBlank()) return

        saveLastCardForSsid(
            context = context,
            ssid = effectiveNetwork,
            code = cleanCode,
            time = time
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

    fun cleanRawSsid(raw: String?): String {
        val cleaned = raw
            ?.replace(Regex("[\\u200E\\u200F\\u202A-\\u202E\\u200B\\uFEFF]"), "")
            ?.trim()
            .orEmpty()
        if (cleaned.isBlank() || cleaned.equals(UNKNOWN_SSID, ignoreCase = true)) {
            return ""
        }
        return if (cleaned.length >= 2 && cleaned.startsWith("\"") && cleaned.endsWith("\"")) {
            cleaned.substring(1, cleaned.length - 1).trim()
        } else {
            cleaned
        }
    }

    internal fun resetInMemoryCacheForTest() {
        synchronized(lock) {
            isInitialized = false
            _entriesFlow.value = emptyMap()
        }
    }

    private fun ensureLoaded(context: Context) {
        if (isInitialized) return
        synchronized(lock) {
            if (isInitialized) return
            _entriesFlow.value = readMapFromPrefsLocked(context)
            isInitialized = true
        }
    }

    private fun readMapFromPrefsLocked(context: Context): Map<String, ProviderCardEntry> {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val rawJson = prefs.getString(KEY_LAST_CARD_BY_PROVIDER, null).orEmpty()
        val parsed = LinkedHashMap<String, ProviderCardEntry>()
        if (rawJson.isNotBlank()) {
            runCatching {
                val root = JSONObject(rawJson)
                val keys = root.keys()
                while (keys.hasNext()) {
                    val key = keys.next().trim().uppercase(Locale.ROOT)
                    val obj = root.optJSONObject(key) ?: continue
                    val code = obj.optString("code", "").trim()
                    val ssid = obj.optString("ssid", "").trim()
                    val time = obj.optLong("time", 0L)
                    if (key.isNotBlank() && code.isNotBlank()) {
                        parsed[key] = ProviderCardEntry(code = code, ssid = ssid, time = time)
                    }
                }
            }
        }
        return parsed.toMap()
    }

    private fun persistLocked(
        context: Context,
        map: Map<String, ProviderCardEntry>
    ) {
        val root = JSONObject()
        for ((key, entry) in map) {
            val item = JSONObject().apply {
                put("code", entry.code)
                put("ssid", entry.ssid)
                put("time", entry.time)
            }
            root.put(key, item)
        }
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LAST_CARD_BY_PROVIDER, root.toString())
                .apply()
        }
    }
}
