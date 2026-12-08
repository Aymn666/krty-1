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
import com.example.service.CardDispatchCoordinator
import com.example.session.NetworkIdentityNormalizer
import com.example.session.NetworkSession
import com.example.session.diagnostics.LastCardDiagnosticEventType
import com.example.session.diagnostics.LastCardDiagnosticStore
import com.example.session.diagnostics.LastCardIdentityResolution
import com.example.session.diagnostics.LastCardIdentitySource
import com.example.session.diagnostics.LastCardReadSource
import com.example.session.diagnostics.LastCardSaveResultStatus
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

data class SaveLastCardOutcome(
    val status: LastCardSaveResultStatus,
    val providerKey: String = "",
    val ssid: String = "",
    val storedKey: String = "",
    val skipReason: String? = null
) {
    val saved: Boolean get() = status == LastCardSaveResultStatus.SUCCESS
}

data class LastCardLookupOutcome(
    val card: LastProviderCard? = null,
    val identity: LastCardIdentityResolution = LastCardIdentityResolution(),
    val storedKey: String = "",
    val hasStoredKey: Boolean = false,
    val readSource: LastCardReadSource = LastCardReadSource.NONE,
    val disableReason: String = "لا يوجد كرت سابق لهذه الشبكة"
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

    /**
     * Centralized provider extraction delegated directly to [NetworkIdentityNormalizer.providerKey].
     */
    fun getProviderKey(ssid: String?): String = NetworkIdentityNormalizer.providerKey(ssid)

    fun maskCardCode(code: String): String {
        val clean = code.trim()
        return if (clean.length >= 6) {
            "${clean.take(4)}••${clean.takeLast(2)}"
        } else {
            clean
        }
    }

    /**
     * Resolves network identity strictly for the "Last Card for This Network" feature.
     * Priority 1: Single [KartiApplication.networkSessionRepository] snapshot when connected & valid.
     * Priority 2: Safe current-attempt / live-Wi-Fi fallback (never `SettingsDataStore.lastNetworkName`
     *             and never stale SSIDs after an explicit `NetworkSessionRepository.onWifiLost`).
     */
    fun resolveLastCardIdentity(
        context: Context,
        vararg fallbackCandidates: String?,
        allowDetectedCoordinatorFallback: Boolean = true,
        allowAttemptCandidatesWhenDisconnected: Boolean = false
    ): LastCardIdentityResolution {
        val appContext = context.applicationContext
        val session = readActiveNetworkSession(appContext)
        if (session != null && session.isWifiConnected && !session.isSsidMissing) {
            val cleanSessionSsid = cleanRawSsid(session.ssid)
            val cleanProvider = session.providerKey.trim().uppercase(Locale.ROOT)
                .ifBlank { getProviderKey(cleanSessionSsid) }
            if (cleanSessionSsid.isNotBlank() && cleanProvider.isNotBlank()) {
                return LastCardIdentityResolution(
                    ssid = cleanSessionSsid,
                    providerKey = cleanProvider,
                    source = LastCardIdentitySource.NETWORK_SESSION,
                    sessionId = session.sessionId
                )
            }
        }

        val explicitlyDisconnected = session != null && !session.isWifiConnected && session.lastUpdatedAt > 0L

        if (!explicitlyDisconnected || allowAttemptCandidatesWhenDisconnected) {
            for (candidate in fallbackCandidates) {
                val cleaned = cleanRawSsid(candidate)
                val provider = getProviderKey(cleaned)
                if (cleaned.isNotBlank() && provider.isNotBlank()) {
                    return LastCardIdentityResolution(
                        ssid = cleaned,
                        providerKey = provider,
                        source = LastCardIdentitySource.LEGACY_FALLBACK,
                        sessionId = session?.sessionId.orEmpty()
                    )
                }
            }
        }

        if (!explicitlyDisconnected || hasActiveWifiTransport(appContext)) {
            val live = resolveCurrentWifiSsid(appContext)
            val liveProvider = getProviderKey(live)
            if (live.isNotBlank() && liveProvider.isNotBlank()) {
                return LastCardIdentityResolution(
                    ssid = live,
                    providerKey = liveProvider,
                    source = LastCardIdentitySource.LEGACY_FALLBACK,
                    sessionId = session?.sessionId.orEmpty()
                )
            }
        }

        if (allowDetectedCoordinatorFallback && !explicitlyDisconnected) {
            val detected = cleanRawSsid(CardDispatchCoordinator.detectedNetworkName.value)
            val detectedProvider = getProviderKey(detected)
            if (detected.isNotBlank() && detectedProvider.isNotBlank()) {
                return LastCardIdentityResolution(
                    ssid = detected,
                    providerKey = detectedProvider,
                    source = LastCardIdentitySource.LEGACY_FALLBACK,
                    sessionId = session?.sessionId.orEmpty()
                )
            }
        }

        return LastCardIdentityResolution(
            ssid = "",
            providerKey = "",
            source = LastCardIdentitySource.NONE,
            sessionId = session?.sessionId.orEmpty()
        )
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
        val cleanSsid = cleanRawSsid(ssid)
        val provider = getProviderKey(cleanSsid)
        return saveSuccessfulCardForAttempt(
            context = context,
            fixedSsid = cleanSsid,
            fixedProviderKey = provider,
            cardCode = cardCode,
            identitySource = LastCardIdentitySource.LEGACY_FALLBACK,
            time = time
        ).saved
    }

    /**
     * Commits a verified login card using attempt-frozen identity values (`fixedSsid`, `fixedProviderKey`)
     * and records privacy-safe diagnostic outcomes.
     */
    fun saveSuccessfulCardForAttempt(
        context: Context,
        fixedSsid: String,
        fixedProviderKey: String = "",
        cardCode: String,
        identitySource: LastCardIdentitySource = LastCardIdentitySource.LEGACY_FALLBACK,
        time: Long = System.currentTimeMillis()
    ): SaveLastCardOutcome {
        val appContext = context.applicationContext
        ensureListenerRegistered(appContext)
        val diag = LastCardDiagnosticStore.getInstance(appContext)

        val cleanCode = cardCode.trim()
        val maskedCode = maskCardCode(cleanCode)
        val cleanSsid = cleanRawSsid(fixedSsid)
        val resolvedProvider = fixedProviderKey.trim().uppercase(Locale.ROOT)
            .ifBlank { getProviderKey(cleanSsid) }
        val keyName = if (resolvedProvider.isNotBlank()) codeKey(resolvedProvider) else ""

        diag.recordSaveAttempt(
            ssid = cleanSsid,
            providerKey = resolvedProvider,
            identitySource = identitySource,
            storedKey = keyName,
            maskedCode = maskedCode
        )

        if (cleanCode.isBlank()) {
            diag.recordSaveSkipped(
                eventType = LastCardDiagnosticEventType.LAST_CARD_SAVE_SKIPPED_NO_CODE,
                ssid = cleanSsid,
                providerKey = resolvedProvider,
                identitySource = identitySource,
                storedKey = keyName,
                maskedCode = "",
                reason = "card_code_blank"
            )
            debugLog("saveSkipped reason=card_code_blank providerKey='$resolvedProvider'")
            return SaveLastCardOutcome(
                status = LastCardSaveResultStatus.SKIPPED,
                providerKey = resolvedProvider,
                ssid = cleanSsid,
                storedKey = keyName,
                skipReason = "card_code_blank"
            )
        }

        if (cleanSsid.isBlank() ||
            cleanSsid.equals(UNKNOWN_SSID, ignoreCase = true) ||
            resolvedProvider.isBlank()
        ) {
            diag.recordSaveSkipped(
                eventType = LastCardDiagnosticEventType.LAST_CARD_SAVE_SKIPPED_NO_NETWORK,
                ssid = cleanSsid,
                providerKey = resolvedProvider,
                identitySource = identitySource,
                storedKey = keyName,
                maskedCode = maskedCode,
                reason = "network_identity_missing"
            )
            debugLog("saveSkipped reason=network_identity_missing ssid='$cleanSsid' providerKey='$resolvedProvider'")
            return SaveLastCardOutcome(
                status = LastCardSaveResultStatus.SKIPPED,
                providerKey = resolvedProvider,
                ssid = cleanSsid,
                storedKey = keyName,
                skipReason = "network_identity_missing"
            )
        }

        val committed = synchronized(lock) {
            runCatching {
                prefs(appContext)
                    .edit()
                    .putString(keyName, cleanCode)
                    .putString(ssidKey(resolvedProvider), cleanSsid)
                    .putLong(timeKey(resolvedProvider), time)
                    .commit()
            }.getOrDefault(false)
        }

        if (committed) {
            bumpVersion()
            diag.recordSaveSuccess(
                ssid = cleanSsid,
                providerKey = resolvedProvider,
                identitySource = identitySource,
                storedKey = keyName,
                maskedCode = maskedCode,
                savedTimeMs = time
            )
            debugLog(
                "saveResult providerKey=$resolvedProvider ssid='$cleanSsid' masked=$maskedCode committed=true"
            )
            return SaveLastCardOutcome(
                status = LastCardSaveResultStatus.SUCCESS,
                providerKey = resolvedProvider,
                ssid = cleanSsid,
                storedKey = keyName
            )
        } else {
            diag.recordSaveFailed(
                ssid = cleanSsid,
                providerKey = resolvedProvider,
                identitySource = identitySource,
                storedKey = keyName,
                maskedCode = maskedCode,
                reason = "shared_prefs_commit_returned_false"
            )
            debugLog("saveFailed providerKey=$resolvedProvider ssid='$cleanSsid' committed=false")
            return SaveLastCardOutcome(
                status = LastCardSaveResultStatus.FAILED,
                providerKey = resolvedProvider,
                ssid = cleanSsid,
                storedKey = keyName,
                skipReason = "shared_prefs_commit_returned_false"
            )
        }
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
     * Synchronous Quick-Menu lookup backed by `NetworkSessionRepository` first, then safe fallback.
     * Matches purely by unified `providerKey` (`last_card_code_<PROVIDER>`), never full SSID equality.
     */
    fun readQuickMenuCardSync(
        context: Context,
        vararg liveHints: String?,
        emitDiagnostics: Boolean = true
    ): LastCardLookupOutcome {
        val appContext = context.applicationContext
        val identity = resolveLastCardIdentity(
            context = appContext,
            *liveHints,
            allowDetectedCoordinatorFallback = true,
            allowAttemptCandidatesWhenDisconnected = false
        )
        if (identity.providerKey.isBlank()) {
            val reason = "تعذر تحديد هوية الشبكة الحالية"
            if (emitDiagnostics) {
                LastCardDiagnosticStore.getInstance(appContext).recordReadOutcome(
                    bubbleSsid = identity.ssid,
                    bubbleProviderKey = "",
                    identitySource = identity.source,
                    storedKey = "",
                    hasStoredKey = false,
                    cardFound = false,
                    maskedCardCode = "",
                    lastSavedTimeMs = 0L,
                    lastSavedSsid = "",
                    readSource = LastCardReadSource.NONE,
                    buttonDisableReason = reason,
                    emitBubbleRefresh = true
                )
            }
            return LastCardLookupOutcome(
                card = null,
                identity = identity,
                storedKey = "",
                hasStoredKey = false,
                readSource = LastCardReadSource.NONE,
                disableReason = reason
            )
        }

        val expectedKey = codeKey(identity.providerKey)
        val hasExactKey = prefs(appContext).contains(expectedKey) &&
            !prefs(appContext).getString(expectedKey, null).isNullOrBlank()
        val match = getLastCardByProvider(appContext, identity.providerKey)
        if (match != null && match.code.isNotBlank()) {
            val actualKey = codeKey(match.providerKey.ifBlank { identity.providerKey })
            if (emitDiagnostics) {
                LastCardDiagnosticStore.getInstance(appContext).recordReadOutcome(
                    bubbleSsid = identity.ssid,
                    bubbleProviderKey = identity.providerKey,
                    identitySource = identity.source,
                    storedKey = actualKey,
                    hasStoredKey = true,
                    cardFound = true,
                    maskedCardCode = maskCardCode(match.code),
                    lastSavedTimeMs = match.time,
                    lastSavedSsid = match.ssid,
                    readSource = LastCardReadSource.SHARED_PREFERENCES,
                    buttonDisableReason = "مفعّل",
                    emitBubbleRefresh = true
                )
            }
            return LastCardLookupOutcome(
                card = match,
                identity = identity,
                storedKey = actualKey,
                hasStoredKey = true,
                readSource = LastCardReadSource.SHARED_PREFERENCES,
                disableReason = "مفعّل"
            )
        }

        val reason = "لا يوجد كرت سابق لهذه الشبكة"
        if (emitDiagnostics) {
            LastCardDiagnosticStore.getInstance(appContext).recordReadOutcome(
                bubbleSsid = identity.ssid,
                bubbleProviderKey = identity.providerKey,
                identitySource = identity.source,
                storedKey = expectedKey,
                hasStoredKey = hasExactKey,
                cardFound = false,
                maskedCardCode = "",
                lastSavedTimeMs = 0L,
                lastSavedSsid = "",
                readSource = LastCardReadSource.NONE,
                buttonDisableReason = reason,
                emitBubbleRefresh = true
            )
        }
        return LastCardLookupOutcome(
            card = null,
            identity = identity,
            storedKey = expectedKey,
            hasStoredKey = hasExactKey,
            readSource = LastCardReadSource.NONE,
            disableReason = reason
        )
    }

    /**
     * Full Quick-Menu lookup: reads SharedPreferences first and checks Room fallback once if absent.
     */
    suspend fun loadLastCardForQuickMenu(
        context: Context,
        vararg liveHints: String?,
        emitDiagnostics: Boolean = true
    ): LastCardLookupOutcome {
        val appContext = context.applicationContext
        val syncOutcome = readQuickMenuCardSync(
            context = appContext,
            *liveHints,
            emitDiagnostics = false
        )
        if (syncOutcome.card != null) {
            if (emitDiagnostics) {
                LastCardDiagnosticStore.getInstance(appContext).recordReadOutcome(
                    bubbleSsid = syncOutcome.identity.ssid,
                    bubbleProviderKey = syncOutcome.identity.providerKey,
                    identitySource = syncOutcome.identity.source,
                    storedKey = syncOutcome.storedKey,
                    hasStoredKey = true,
                    cardFound = true,
                    maskedCardCode = maskCardCode(syncOutcome.card.code),
                    lastSavedTimeMs = syncOutcome.card.time,
                    lastSavedSsid = syncOutcome.card.ssid,
                    readSource = LastCardReadSource.SHARED_PREFERENCES,
                    buttonDisableReason = "مفعّل",
                    emitBubbleRefresh = true
                )
            }
            return syncOutcome
        }

        val providerKey = syncOutcome.identity.providerKey
        if (providerKey.isNotBlank()) {
            val migrated = findRoomFallbackAndMigrate(
                context = appContext,
                ssidOrProvider = syncOutcome.identity.ssid.ifBlank { providerKey }
            )
            if (migrated != null && migrated.code.isNotBlank()) {
                val actualKey = codeKey(migrated.providerKey.ifBlank { providerKey })
                if (emitDiagnostics) {
                    LastCardDiagnosticStore.getInstance(appContext).recordReadOutcome(
                        bubbleSsid = syncOutcome.identity.ssid,
                        bubbleProviderKey = providerKey,
                        identitySource = syncOutcome.identity.source,
                        storedKey = actualKey,
                        hasStoredKey = true,
                        cardFound = true,
                        maskedCardCode = maskCardCode(migrated.code),
                        lastSavedTimeMs = migrated.time,
                        lastSavedSsid = migrated.ssid,
                        readSource = LastCardReadSource.ROOM_MIGRATION,
                        buttonDisableReason = "مفعّل",
                        emitBubbleRefresh = true,
                        migratedFromRoom = true
                    )
                }
                return LastCardLookupOutcome(
                    card = migrated,
                    identity = syncOutcome.identity,
                    storedKey = actualKey,
                    hasStoredKey = true,
                    readSource = LastCardReadSource.ROOM_MIGRATION,
                    disableReason = "مفعّل"
                )
            }
        }

        if (emitDiagnostics) {
            LastCardDiagnosticStore.getInstance(appContext).recordReadOutcome(
                bubbleSsid = syncOutcome.identity.ssid,
                bubbleProviderKey = syncOutcome.identity.providerKey,
                identitySource = syncOutcome.identity.source,
                storedKey = syncOutcome.storedKey,
                hasStoredKey = syncOutcome.hasStoredKey,
                cardFound = false,
                maskedCardCode = "",
                lastSavedTimeMs = 0L,
                lastSavedSsid = "",
                readSource = LastCardReadSource.NONE,
                buttonDisableReason = syncOutcome.disableReason,
                emitBubbleRefresh = true
            )
        }
        return syncOutcome
    }

    /**
     * Fallback lookup in Room for confirmed/submitted cards (`isAutoSubmitted == true`, ordered by scannedAt DESC).
     * Never matches rows with blank `networkName`; migrates a valid match once into SharedPreferences flat keys.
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
            record.isAutoSubmitted &&
                cleanCode.isNotBlank() &&
                cleanNet.isNotBlank() &&
                getProviderKey(cleanNet) == targetKey
        } ?: return null

        val cleanNet = cleanRawSsid(matchingRecord.networkName)
        val cleanCode = matchingRecord.cardCode.trim()
        val migratedKey = codeKey(targetKey)
        val committed = synchronized(lock) {
            runCatching {
                prefs(appContext)
                    .edit()
                    .putString(migratedKey, cleanCode)
                    .putString(ssidKey(targetKey), cleanNet)
                    .putLong(timeKey(targetKey), matchingRecord.scannedAt)
                    .commit()
            }.getOrDefault(false)
        }
        if (committed) {
            bumpVersion()
        }
        debugLog(
            "roomFallbackMigrated providerKey=$targetKey roomSsid='$cleanNet' masked=${maskCardCode(cleanCode)} committed=$committed"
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

    fun cleanRawSsid(raw: String?): String = NetworkIdentityNormalizer.cleanSsid(raw)

    private fun readActiveNetworkSession(appContext: Context): NetworkSession? {
        return KartiApplication.fromOrNull(appContext)
            ?.networkSessionRepository
            ?.currentSession
            ?.value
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

