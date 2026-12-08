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
    val time: Long
)

/**
 * Persistent local storage for `lastCardByProvider`:
 * Maps normalized Wi-Fi provider keys (e.g. "FADHA", "AQAMAR", "SPIDER", "ATAQ", "STEP")
 * to the most recently used valid voucher `{ code, time }`.
 */
object ProviderCardStore {

    private const val PREFS_NAME = "karti_provider_cards_prefs"
    private const val KEY_LAST_CARD_BY_PROVIDER = "lastCardByProvider"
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
        ensureLoaded(context)
        return _entriesFlow.value
    }

    fun getProviderKey(ssid: String): String {
        var s = ssid
            .trim()
            .removeSurrounding("\"")
            .uppercase(Locale.ROOT)
            .replace(Regex("^[#_]+"), "")
            .trim()
        s = s.split('.', '_', '-', ' ').firstOrNull().orEmpty().trim()
        if (s.contains("FADHA")) return "FADHA"
        if (s.contains("AQAMAR")) return "AQAMAR"
        if (s.contains("SPIDER")) return "SPIDER"
        if (s.contains("ATAQ")) return "ATAQ"
        if (s.contains("STEP") || s.contains("STPE")) return "STEP"
        return s
    }

    fun maskCardCode(code: String): String {
        val clean = code.trim()
        return when {
            clean.length > 6 -> "${clean.take(4)}••${clean.takeLast(2)}"
            clean.length == 6 -> "${clean.take(2)}••${clean.takeLast(2)}"
            clean.length >= 3 -> "${clean.take(1)}••${clean.takeLast(1)}"
            else -> "••"
        }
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
        time: Long = System.currentTimeMillis()
    ) {
        val cleanKey = providerKey.trim().uppercase(Locale.ROOT)
        val cleanCode = code.trim()
        if (cleanKey.isBlank() || cleanCode.isBlank()) return

        synchronized(lock) {
            ensureLoadedLocked(context)
            val updated = _entriesFlow.value.toMutableMap()
            updated[cleanKey] = ProviderCardEntry(code = cleanCode, time = time)
            persistLocked(context, updated)
            _entriesFlow.value = updated.toMap()
        }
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
        val effectiveNetwork = liveSsid.ifBlank { fallbackNetworkName.trim() }
        if (effectiveNetwork.isBlank()) return

        val providerKey = getProviderKey(effectiveNetwork)
        if (providerKey.isBlank()) return

        saveCardForProvider(
            context = context,
            providerKey = providerKey,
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
            ?.replace("\u200B", "")
            ?.replace("\uFEFF", "")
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
            ensureLoadedLocked(context)
        }
    }

    private fun ensureLoadedLocked(context: Context) {
        if (isInitialized) return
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
                    val time = obj.optLong("time", 0L)
                    if (key.isNotBlank() && code.isNotBlank()) {
                        parsed[key] = ProviderCardEntry(code = code, time = time)
                    }
                }
            }
        }
        _entriesFlow.value = parsed.toMap()
        isInitialized = true
    }

    private fun persistLocked(
        context: Context,
        map: Map<String, ProviderCardEntry>
    ) {
        val root = JSONObject()
        for ((key, entry) in map) {
            val item = JSONObject().apply {
                put("code", entry.code)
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
