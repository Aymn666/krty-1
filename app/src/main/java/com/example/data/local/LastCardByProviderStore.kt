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
import com.example.session.diagnostics.LastCardSaveRejectedReason
import com.example.session.diagnostics.LastCardSaveResultStatus
import com.example.session.diagnostics.LastCardSuccessEvidence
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
    val skipReason: String? = null,
    val rejectedReason: LastCardSaveRejectedReason = LastCardSaveRejectedReason.NONE,
    val successEvidence: LastCardSuccessEvidence = LastCardSuccessEvidence.UNKNOWN,
    val identitySource: LastCardIdentitySource = LastCardIdentitySource.NONE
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

data class PortalSaveVerificationInput(
    val wasActuallySubmitted: Boolean,
    val pageUrl: String = "",
    val hasLoginInput: Boolean = false,
    val bodyText: String = "",
    val hasErrorKeywords: Boolean = false,
    val errorMessage: String = "",
    val alertMessage: String = "",
    val hasLogoutControl: Boolean = false,
    val hasBalanceKeywords: Boolean = false,
    val balanceText: String = "",
    val timeLeftText: String = "",
    val isKnownSuccessUrl: Boolean = false,
    val hasVerifiedInternetAccess: Boolean = false
)

data class PortalSaveVerificationDecision(
    val shouldSave: Boolean,
    val evidence: LastCardSuccessEvidence = LastCardSuccessEvidence.UNKNOWN,
    val rejectedReason: LastCardSaveRejectedReason = LastCardSaveRejectedReason.NONE,
    val reasonMessage: String = ""
)

/**
 * Single source of truth for storing and retrieving the last successfully used card code
 * per unified Wi-Fi network provider.
 *
 * Uses applicationContext + SharedPreferences("karti_bubble_fast_prefs") with independent flat keys:
 * - last_card_code_<PROVIDER>
 * - last_card_ssid_<PROVIDER>
 * - last_card_time_<PROVIDER>
 *
 * Strict provider isolation rules:
 * - Never extracts `providerKey` from `portalUrl`, `portalHost`, `gatewayHost`, URL paths, or `c.net`.
 * - `providerKey` comes solely from `NetworkSessionRepository` or trusted Wi-Fi SSIDs.
 * - One-time cache cleanup (`last_card_store_schema_version = 2`) purges pre-isolation polluted keys
 *   without touching Room card history.
 */
object LastCardByProviderStore {

    const val PREFS_NAME = "karti_bubble_fast_prefs"
    const val KEY_SCHEMA_VERSION = "last_card_store_schema_version"
    const val CURRENT_SCHEMA_VERSION = 2

    private const val KEY_CODE_PREFIX = "last_card_code_"
    private const val KEY_SSID_PREFIX = "last_card_ssid_"
    private const val KEY_TIME_PREFIX = "last_card_time_"
    private const val LEGACY_JSON_KEY = "last_card_by_provider"
    private const val UNKNOWN_SSID = "<unknown ssid>"
    private const val UNAVAILABLE_SSID_AR = "غير متاح"
    private const val LOG_TAG = "LAST_CARD"
    private const val SAVE_DEDUPE_WINDOW_MS = 15_000L
    const val DEFAULT_SAVE_SESSION_WAIT_MS = 1_500L
    const val DEFAULT_SAVE_SESSION_POLL_MS = 250L
    const val SKIP_REASON_ALREADY_AUTHENTICATED_NO_SUBMIT = "already_authenticated_without_submit"

    private data class CommittedAttemptFingerprint(
        val code: String,
        val providerKey: String,
        val sessionId: String,
        val attemptId: String,
        val committedAtMs: Long
    )

    private val lock = Any()
    private val _updatesFlow = MutableStateFlow(0L)
    val updatesFlow: StateFlow<Long> = _updatesFlow.asStateFlow()

    @Volatile
    private var prefsListenerRegistered = false

    @Volatile
    private var lastCommittedAttempt: CommittedAttemptFingerprint? = null

    private val explicitPortalErrorPhrases = listOf(
        "المستخدم غير موجود",
        "الكرت غير صحيح",
        "البطاقة غير صحيحة",
        "رمز الدخول غير صحيح",
        "رقم الكرت غير صحيح",
        "غير صحيح",
        "غير صالح",
        "منتهي",
        "منتهية",
        "انتهت",
        "نفاد",
        "نفذ",
        "مستخدم حاليا",
        "مستخدم حالياً",
        "تم استخدام",
        "لا يوجد رصيد",
        "مستنفد",
        "محظور",
        "موقوف",
        "معطل",
        "invalid",
        "expired",
        "not found",
        "wrong",
        "already in use",
        "no more",
        "failed",
        "denied",
        "blocked"
    )

    private val loginPromptPhrases = listOf(
        "أدخل رقم الكرت",
        "ادخل رقم الكرت",
        "ادخل رمز الدخول",
        "أدخل رمز الدخول",
        "enter voucher",
        "enter card"
    )

    // Strong reference so SharedPreferences does not garbage-collect the listener.
    private val prefsChangeListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null ||
                key.startsWith(KEY_CODE_PREFIX) ||
                key.startsWith(KEY_SSID_PREFIX) ||
                key.startsWith(KEY_TIME_PREFIX) ||
                key == LEGACY_JSON_KEY ||
                key == KEY_SCHEMA_VERSION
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
     * One-time isolation migration (`last_card_store_schema_version = 2`):
     * Clears only fast Last Card keys (`last_card_code_*`, `last_card_ssid_*`, `last_card_time_*`)
     * in `karti_bubble_fast_prefs`. Never modifies or deletes Room history.
     */
    fun ensureSchemaMigrated(context: Context): Boolean {
        val appContext = context.applicationContext
        val sp = prefs(appContext)
        if (sp.getInt(KEY_SCHEMA_VERSION, 0) >= CURRENT_SCHEMA_VERSION) {
            return false
        }

        val removedCount = synchronized(lock) {
            val currentVersion = sp.getInt(KEY_SCHEMA_VERSION, 0)
            if (currentVersion >= CURRENT_SCHEMA_VERSION) {
                return@synchronized -1
            }
            val keysToRemove = sp.all.keys.filter { key ->
                key.startsWith(KEY_CODE_PREFIX) ||
                    key.startsWith(KEY_SSID_PREFIX) ||
                    key.startsWith(KEY_TIME_PREFIX) ||
                    key == LEGACY_JSON_KEY
            }
            val editor = sp.edit()
            for (k in keysToRemove) {
                editor.remove(k)
            }
            editor.putInt(KEY_SCHEMA_VERSION, CURRENT_SCHEMA_VERSION)
            editor.commit()
            lastCommittedAttempt = null
            keysToRemove.size
        }

        if (removedCount < 0) return false
        bumpVersion()
        LastCardDiagnosticStore.getInstance(appContext).recordCacheCleared(removedCount)
        debugLog("schemaMigrated version=$CURRENT_SCHEMA_VERSION clearedKeys=$removedCount")
        return true
    }

    fun resetForTesting() {
        synchronized(lock) {
            lastCommittedAttempt = null
        }
    }

    /**
     * Centralized provider extraction delegated directly to [NetworkIdentityNormalizer.providerKey].
     * Strictly refuses portal URLs, portal hosts (e.g. `c.net`), and URL paths.
     */
    fun getProviderKey(ssid: String?): String {
        val cleanSsid = cleanRawSsid(ssid)
        if (cleanSsid.isBlank()) return ""
        return NetworkIdentityNormalizer.providerKey(cleanSsid)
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
     * Strict portal login verification deciding whether a post-submit page is genuinely logged in
     * (never relies on mere URL changes like `/login` -> `/index.html`).
     */
    fun evaluatePortalLoginSuccessForSave(
        input: PortalSaveVerificationInput
    ): PortalSaveVerificationDecision {
        if (!input.wasActuallySubmitted) {
            return PortalSaveVerificationDecision(
                shouldSave = false,
                rejectedReason = LastCardSaveRejectedReason.NO_SUCCESS_EVIDENCE,
                reasonMessage = "not_actually_submitted"
            )
        }

        val bodyLower = input.bodyText.lowercase(Locale.ROOT)
        val combinedErrorLower = buildString {
            append(input.errorMessage.trim())
            append(' ')
            append(input.alertMessage.trim())
        }.trim().lowercase(Locale.ROOT)

        val explicitErrorMatch = explicitPortalErrorPhrases.any { phrase ->
            val lowPhrase = phrase.lowercase(Locale.ROOT)
            combinedErrorLower.contains(lowPhrase) || bodyLower.contains(lowPhrase)
        }
        val hasPortalError = input.alertMessage.isNotBlank() ||
            input.errorMessage.isNotBlank() ||
            explicitErrorMatch ||
            (input.hasErrorKeywords && (input.hasLoginInput || !input.hasLogoutControl))

        if (hasPortalError) {
            return PortalSaveVerificationDecision(
                shouldSave = false,
                rejectedReason = LastCardSaveRejectedReason.PORTAL_ERROR_DETECTED,
                reasonMessage = input.errorMessage.ifBlank { input.alertMessage }.ifBlank { "portal_error_detected" }
            )
        }

        val promptVisible = loginPromptPhrases.any { bodyLower.contains(it.lowercase(Locale.ROOT)) } ||
            (!input.hasLogoutControl && (bodyLower.contains("دخول الإنترنت") || bodyLower.contains("دخول للإنترنت")))

        if (input.hasLoginInput || promptVisible) {
            return PortalSaveVerificationDecision(
                shouldSave = false,
                rejectedReason = LastCardSaveRejectedReason.LOGIN_INPUT_STILL_VISIBLE,
                reasonMessage = "login_input_or_prompt_visible"
            )
        }

        val hasRealBalanceOrTime = input.balanceText.isNotBlank() ||
            input.timeLeftText.isNotBlank() ||
            input.hasBalanceKeywords

        val knownStatusUrl = input.isKnownSuccessUrl || WifiPortalHelper.isBalanceOrStatusUrl(input.pageUrl)

        return when {
            input.hasLogoutControl -> PortalSaveVerificationDecision(
                shouldSave = true,
                evidence = LastCardSuccessEvidence.LOGOUT_CONTROL
            )
            hasRealBalanceOrTime -> PortalSaveVerificationDecision(
                shouldSave = true,
                evidence = LastCardSuccessEvidence.BALANCE_DATA
            )
            knownStatusUrl -> PortalSaveVerificationDecision(
                shouldSave = true,
                evidence = LastCardSuccessEvidence.STATUS_PAGE
            )
            input.hasVerifiedInternetAccess -> PortalSaveVerificationDecision(
                shouldSave = true,
                evidence = LastCardSuccessEvidence.INTERNET_ACCESS
            )
            else -> PortalSaveVerificationDecision(
                shouldSave = false,
                rejectedReason = LastCardSaveRejectedReason.NO_SUCCESS_EVIDENCE,
                reasonMessage = "no_verified_success_evidence"
            )
        }
    }

    /**
     * Resolves network identity strictly for the "Last Card for This Network" feature.
     * Priority 1: Single [KartiApplication.networkSessionRepository] snapshot when connected & valid.
     * Priority 2: Safe current-attempt / live-Wi-Fi fallback (never `SettingsDataStore.lastNetworkName`,
     *             never `portalUrl` / `portalHost` / `c.net`, and never stale SSIDs after `onWifiLost`).
     */
    fun resolveLastCardIdentity(
        context: Context,
        vararg fallbackCandidates: String?,
        allowDetectedCoordinatorFallback: Boolean = true,
        allowAttemptCandidatesWhenDisconnected: Boolean = false,
        portalUrlHint: String? = null
    ): LastCardIdentityResolution {
        val appContext = context.applicationContext
        val session = readActiveNetworkSession(appContext)
        val portalHostEvidence = NetworkIdentityNormalizer.extractPortalHostForEvidence(
            portalUrlHint?.takeIf { it.isNotBlank() } ?: session?.portalUrl
        )
        val sessionProvider = if (session != null && session.isWifiConnected && !session.isSsidMissing) {
            val cleanSessionSsid = cleanRawSsid(session.ssid)
            if (cleanSessionSsid.isNotBlank()) {
                session.providerKey.trim()
                    .takeUnless { NetworkIdentityNormalizer.isPortalUrlOrHost(it) || it == UNAVAILABLE_SSID_AR }
                    ?.uppercase(Locale.ROOT)
                    .orEmpty()
                    .ifBlank { getProviderKey(cleanSessionSsid) }
            } else {
                ""
            }
        } else {
            ""
        }

        if (session != null && session.isWifiConnected && !session.isSsidMissing) {
            val cleanSessionSsid = cleanRawSsid(session.ssid)
            if (cleanSessionSsid.isNotBlank() && sessionProvider.isNotBlank()) {
                return LastCardIdentityResolution(
                    ssid = cleanSessionSsid,
                    providerKey = sessionProvider,
                    source = LastCardIdentitySource.NETWORK_SESSION,
                    sessionId = session.sessionId,
                    networkSessionProviderKey = sessionProvider,
                    portalHostEvidence = portalHostEvidence,
                    wasPortalHostUsedAsProvider = false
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
                        sessionId = session?.sessionId.orEmpty(),
                        networkSessionProviderKey = sessionProvider,
                        portalHostEvidence = portalHostEvidence,
                        wasPortalHostUsedAsProvider = false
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
                    sessionId = session?.sessionId.orEmpty(),
                    networkSessionProviderKey = sessionProvider,
                    portalHostEvidence = portalHostEvidence,
                    wasPortalHostUsedAsProvider = false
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
                    sessionId = session?.sessionId.orEmpty(),
                    networkSessionProviderKey = sessionProvider,
                    portalHostEvidence = portalHostEvidence,
                    wasPortalHostUsedAsProvider = false
                )
            }
        }

        return LastCardIdentityResolution(
            ssid = "",
            providerKey = "",
            source = LastCardIdentitySource.NONE,
            sessionId = session?.sessionId.orEmpty(),
            networkSessionProviderKey = sessionProvider,
            portalHostEvidence = portalHostEvidence,
            wasPortalHostUsedAsProvider = false
        )
    }

    /**
     * Resolves network identity strictly for saving a confirmed successful card:
     * 1) Trusted [NetworkSessionRepository.currentSession] (`isWifiConnected`, non-blank `ssid`, `!isSsidMissing`, non-blank `providerKey`).
     * 2) Immediate Wi-Fi SSID query via `liveWifiSsidProvider` ([resolveCurrentWifiSsid]) + [NetworkIdentityNormalizer.providerKey].
     * 3) Bounded polling up to [waitForSessionTimeoutMs] (every [pollIntervalMs]) on `NetworkSessionRepository` for late callbacks.
     * 4) Attempt-frozen snapshot SSID ([attemptLatestResolvedSsid] then [attemptFixedSsid]) if trusted & yields non-blank `providerKey`.
     * 5) Otherwise [LastCardIdentitySource.NONE] so callers skip saving with [LastCardSaveRejectedReason.NO_TRUSTED_SSID].
     *
     * Never derives `providerKey` from `portalHost` / `portalUrl` / `c.net`, and never reads `SettingsDataStore.lastNetworkName`.
     */
    suspend fun resolveNetworkIdentityForSave(
        context: Context,
        attemptFixedSsid: String = "",
        attemptLatestResolvedSsid: String = "",
        portalUrlHint: String? = null,
        waitForSessionTimeoutMs: Long = DEFAULT_SAVE_SESSION_WAIT_MS,
        pollIntervalMs: Long = DEFAULT_SAVE_SESSION_POLL_MS,
        liveWifiSsidProvider: (Context) -> String = ::resolveCurrentWifiSsid
    ): LastCardIdentityResolution {
        val appContext = context.applicationContext
        val initialSession = readActiveNetworkSession(appContext)
        val portalHostEvidence = NetworkIdentityNormalizer.extractPortalHostForEvidence(
            portalUrlHint?.takeIf { it.isNotBlank() } ?: initialSession?.portalUrl
        )

        // 1. NetworkSessionRepository.currentSession
        resolveTrustedSessionIdentity(initialSession, portalHostEvidence)?.let { return it }

        // 2. Immediate active Wi-Fi query
        val liveSsid = cleanRawSsid(liveWifiSsidProvider(appContext))
        val liveProvider = getProviderKey(liveSsid)
        if (liveSsid.isNotBlank() && liveProvider.isNotBlank()) {
            return LastCardIdentityResolution(
                ssid = liveSsid,
                providerKey = liveProvider,
                source = LastCardIdentitySource.ACTIVE_WIFI_QUERY,
                sessionId = initialSession?.sessionId.orEmpty(),
                networkSessionProviderKey = "",
                portalHostEvidence = portalHostEvidence,
                wasPortalHostUsedAsProvider = false
            )
        }

        // 3. Short bounded poll on NetworkSessionRepository for late SSID callback
        if (waitForSessionTimeoutMs > 0L && pollIntervalMs > 0L) {
            val maxPolls = ((waitForSessionTimeoutMs + pollIntervalMs - 1L) / pollIntervalMs)
                .toInt()
                .coerceAtLeast(1)
            var remaining = waitForSessionTimeoutMs
            var pollCount = 0
            while (remaining > 0L && pollCount < maxPolls) {
                val sleepMs = minOf(pollIntervalMs, remaining)
                kotlinx.coroutines.delay(sleepMs)
                remaining -= sleepMs
                pollCount++
                val polledSession = readActiveNetworkSession(appContext)
                val polledPortalHost = NetworkIdentityNormalizer.extractPortalHostForEvidence(
                    portalUrlHint?.takeIf { it.isNotBlank() } ?: polledSession?.portalUrl
                )
                resolveTrustedSessionIdentity(polledSession, polledPortalHost)?.let { return it }
            }
        }

        // 4. AttemptSnapshot fallback (latestResolvedSsid from NetworkSession during attempt, then fixedSsid)
        val latestSession = readActiveNetworkSession(appContext)
        val latestPortalHost = portalHostEvidence.ifBlank {
            NetworkIdentityNormalizer.extractPortalHostForEvidence(latestSession?.portalUrl)
        }
        for (candidate in listOf(attemptLatestResolvedSsid, attemptFixedSsid)) {
            val cleanCandidate = cleanRawSsid(candidate)
            val provider = getProviderKey(cleanCandidate)
            if (cleanCandidate.isNotBlank() && provider.isNotBlank()) {
                return LastCardIdentityResolution(
                    ssid = cleanCandidate,
                    providerKey = provider,
                    source = LastCardIdentitySource.ATTEMPT_SNAPSHOT,
                    sessionId = latestSession?.sessionId.orEmpty(),
                    networkSessionProviderKey = "",
                    portalHostEvidence = latestPortalHost,
                    wasPortalHostUsedAsProvider = false
                )
            }
        }

        // 5. No trusted network identity available
        return LastCardIdentityResolution(
            ssid = "",
            providerKey = "",
            source = LastCardIdentitySource.NONE,
            sessionId = latestSession?.sessionId.orEmpty(),
            networkSessionProviderKey = "",
            portalHostEvidence = latestPortalHost,
            wasPortalHostUsedAsProvider = false
        )
    }

    private fun resolveTrustedSessionIdentity(
        session: NetworkSession?,
        portalHostEvidence: String
    ): LastCardIdentityResolution? {
        if (session == null || !session.isWifiConnected || session.isSsidMissing) return null
        val cleanSsid = cleanRawSsid(session.ssid)
        val rawProvider = session.providerKey.trim()
        if (cleanSsid.isBlank() || rawProvider.isBlank()) return null
        if (NetworkIdentityNormalizer.isPortalUrlOrHost(rawProvider)) return null
        val provider = rawProvider.uppercase(Locale.ROOT)
        return LastCardIdentityResolution(
            ssid = cleanSsid,
            providerKey = provider,
            source = LastCardIdentitySource.NETWORK_SESSION,
            sessionId = session.sessionId,
            networkSessionProviderKey = provider,
            portalHostEvidence = portalHostEvidence,
            wasPortalHostUsedAsProvider = false
        )
    }

    /**
     * Synchronously commits the last confirmed card for a provider in SharedPreferences.
     * Never saves empty/unknown SSIDs, portal hosts (`c.net`), or blank codes.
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
     * with strict provider-isolation and single-commit deduplication guards.
     */
    fun saveSuccessfulCardForAttempt(
        context: Context,
        fixedSsid: String,
        fixedProviderKey: String = "",
        cardCode: String,
        identitySource: LastCardIdentitySource = LastCardIdentitySource.LEGACY_FALLBACK,
        time: Long = System.currentTimeMillis(),
        sessionId: String = "",
        attemptId: String = "",
        portalHostEvidence: String = "",
        portalUrlEvidence: String = "",
        successEvidence: LastCardSuccessEvidence = LastCardSuccessEvidence.UNKNOWN
    ): SaveLastCardOutcome {
        val appContext = context.applicationContext
        ensureListenerRegistered(appContext)
        ensureSchemaMigrated(appContext)
        val diag = LastCardDiagnosticStore.getInstance(appContext)

        val activeSession = readActiveNetworkSession(appContext)
        val cleanActiveSessionSsid = activeSession?.let { cleanRawSsid(it.ssid) }.orEmpty()
        val activeSessionProvider = if (activeSession != null &&
            activeSession.isWifiConnected &&
            !activeSession.isSsidMissing &&
            cleanActiveSessionSsid.isNotBlank()
        ) {
            activeSession.providerKey.trim()
                .takeUnless {
                    NetworkIdentityNormalizer.isPortalUrlOrHost(it) || it == UNAVAILABLE_SSID_AR
                }
                ?.uppercase(Locale.ROOT)
                .orEmpty()
                .ifBlank { getProviderKey(cleanActiveSessionSsid) }
        } else {
            ""
        }
        val effectiveSessionId = sessionId.ifBlank { activeSession?.sessionId.orEmpty() }
        val resolvedPortalHost = portalHostEvidence.ifBlank {
            NetworkIdentityNormalizer.extractPortalHostForEvidence(
                portalUrlEvidence.ifBlank { activeSession?.portalUrl }
            )
        }

        val cleanCode = cardCode.trim()
        val maskedCode = maskCardCode(cleanCode)
        val cleanSsid = cleanRawSsid(fixedSsid)
        val resolvedProvider = if (NetworkIdentityNormalizer.isPortalUrlOrHost(fixedProviderKey)) {
            ""
        } else {
            fixedProviderKey.trim().uppercase(Locale.ROOT)
        }.ifBlank { getProviderKey(cleanSsid) }
        val keyName = if (resolvedProvider.isNotBlank()) codeKey(resolvedProvider) else ""

        // Duplicate-save suppression guard BEFORE emitting LAST_CARD_SAVE_ATTEMPT or touching prefs
        if (cleanCode.isNotBlank() && resolvedProvider.isNotBlank()) {
            val sp = prefs(appContext)
            val alreadyStoredSameCode = sp.getString(keyName, null)?.trim() == cleanCode
            val suppressed = synchronized(lock) {
                val prev = lastCommittedAttempt
                if (prev != null &&
                    alreadyStoredSameCode &&
                    prev.code == cleanCode &&
                    prev.providerKey == resolvedProvider &&
                    (time - prev.committedAtMs) in 0L..SAVE_DEDUPE_WINDOW_MS &&
                    (effectiveSessionId.isBlank() || prev.sessionId.isBlank() || prev.sessionId == effectiveSessionId) &&
                    (attemptId.isBlank() || prev.attemptId.isBlank() || prev.attemptId == attemptId)
                ) {
                    true
                } else {
                    false
                }
            }
            if (suppressed) {
                debugLog("saveSuppressed reason=DUPLICATE_SAVE_SUPPRESSED providerKey=$resolvedProvider")
                return SaveLastCardOutcome(
                    status = LastCardSaveResultStatus.SKIPPED,
                    providerKey = resolvedProvider,
                    ssid = cleanSsid,
                    storedKey = keyName,
                    skipReason = LastCardSaveRejectedReason.DUPLICATE_SAVE_SUPPRESSED.name,
                    rejectedReason = LastCardSaveRejectedReason.DUPLICATE_SAVE_SUPPRESSED,
                    successEvidence = successEvidence,
                    identitySource = identitySource
                )
            }
        }

        diag.recordSaveAttempt(
            ssid = cleanSsid,
            providerKey = resolvedProvider,
            identitySource = identitySource,
            storedKey = keyName,
            maskedCode = maskedCode,
            networkSessionProviderKey = activeSessionProvider,
            portalHostEvidence = resolvedPortalHost,
            successEvidence = successEvidence
        )

        if (cleanCode.isBlank()) {
            diag.recordSaveSkipped(
                eventType = LastCardDiagnosticEventType.LAST_CARD_SAVE_SKIPPED_NO_CODE,
                ssid = cleanSsid,
                providerKey = resolvedProvider,
                identitySource = identitySource,
                storedKey = keyName,
                maskedCode = "",
                reason = "card_code_blank",
                rejectedReason = LastCardSaveRejectedReason.NO_CARD_CODE,
                networkSessionProviderKey = activeSessionProvider,
                portalHostEvidence = resolvedPortalHost
            )
            debugLog("saveSkipped reason=card_code_blank providerKey='$resolvedProvider'")
            return SaveLastCardOutcome(
                status = LastCardSaveResultStatus.SKIPPED,
                providerKey = resolvedProvider,
                ssid = cleanSsid,
                storedKey = keyName,
                skipReason = "card_code_blank",
                rejectedReason = LastCardSaveRejectedReason.NO_CARD_CODE,
                identitySource = identitySource
            )
        }

        if (cleanSsid.isBlank() ||
            cleanSsid.equals(UNKNOWN_SSID, ignoreCase = true) ||
            cleanSsid == UNAVAILABLE_SSID_AR ||
            NetworkIdentityNormalizer.isPortalUrlOrHost(fixedSsid) ||
            resolvedProvider.isBlank()
        ) {
            diag.recordSaveSkipped(
                eventType = LastCardDiagnosticEventType.LAST_CARD_SAVE_SKIPPED_NO_NETWORK,
                ssid = cleanSsid,
                providerKey = resolvedProvider,
                identitySource = identitySource,
                storedKey = keyName,
                maskedCode = maskedCode,
                reason = "network_identity_missing",
                rejectedReason = LastCardSaveRejectedReason.NO_TRUSTED_SSID,
                networkSessionProviderKey = activeSessionProvider,
                portalHostEvidence = resolvedPortalHost
            )
            debugLog("saveSkipped reason=network_identity_missing ssid='$cleanSsid' providerKey='$resolvedProvider'")
            return SaveLastCardOutcome(
                status = LastCardSaveResultStatus.SKIPPED,
                providerKey = resolvedProvider,
                ssid = cleanSsid,
                storedKey = keyName,
                skipReason = "network_identity_missing",
                rejectedReason = LastCardSaveRejectedReason.NO_TRUSTED_SSID,
                identitySource = identitySource
            )
        }

        if (activeSessionProvider.isNotBlank() && resolvedProvider != activeSessionProvider) {
            diag.recordSaveRejected(
                ssid = cleanSsid,
                providerKey = resolvedProvider,
                identitySource = identitySource,
                storedKey = keyName,
                maskedCode = maskedCode,
                rejectedReason = LastCardSaveRejectedReason.PROVIDER_MISMATCH,
                networkSessionProviderKey = activeSessionProvider,
                portalHostEvidence = resolvedPortalHost,
                reason = "provider_mismatch session=$activeSessionProvider target=$resolvedProvider"
            )
            debugLog("saveRejected reason=PROVIDER_MISMATCH session=$activeSessionProvider target=$resolvedProvider")
            return SaveLastCardOutcome(
                status = LastCardSaveResultStatus.SKIPPED,
                providerKey = resolvedProvider,
                ssid = cleanSsid,
                storedKey = keyName,
                skipReason = LastCardSaveRejectedReason.PROVIDER_MISMATCH.name,
                rejectedReason = LastCardSaveRejectedReason.PROVIDER_MISMATCH,
                identitySource = identitySource
            )
        }

        val committed = synchronized(lock) {
            val committedOk = runCatching {
                prefs(appContext)
                    .edit()
                    .putInt(KEY_SCHEMA_VERSION, CURRENT_SCHEMA_VERSION)
                    .putString(keyName, cleanCode)
                    .putString(ssidKey(resolvedProvider), cleanSsid)
                    .putLong(timeKey(resolvedProvider), time)
                    .commit()
            }.getOrDefault(false)
            if (committedOk) {
                lastCommittedAttempt = CommittedAttemptFingerprint(
                    code = cleanCode,
                    providerKey = resolvedProvider,
                    sessionId = effectiveSessionId,
                    attemptId = attemptId,
                    committedAtMs = time
                )
            }
            committedOk
        }

        if (committed) {
            bumpVersion()
            diag.recordSaveSuccess(
                ssid = cleanSsid,
                providerKey = resolvedProvider,
                identitySource = identitySource,
                storedKey = keyName,
                maskedCode = maskedCode,
                savedTimeMs = time,
                networkSessionProviderKey = activeSessionProvider,
                portalHostEvidence = resolvedPortalHost,
                successEvidence = successEvidence
            )
            debugLog(
                "saveResult providerKey=$resolvedProvider ssid='$cleanSsid' masked=$maskedCode source=$identitySource evidence=$successEvidence committed=true"
            )
            return SaveLastCardOutcome(
                status = LastCardSaveResultStatus.SUCCESS,
                providerKey = resolvedProvider,
                ssid = cleanSsid,
                storedKey = keyName,
                rejectedReason = LastCardSaveRejectedReason.NONE,
                successEvidence = successEvidence,
                identitySource = identitySource
            )
        } else {
            diag.recordSaveFailed(
                ssid = cleanSsid,
                providerKey = resolvedProvider,
                identitySource = identitySource,
                storedKey = keyName,
                maskedCode = maskedCode,
                reason = "shared_prefs_commit_returned_false",
                rejectedReason = LastCardSaveRejectedReason.COMMIT_FAILED,
                networkSessionProviderKey = activeSessionProvider,
                portalHostEvidence = resolvedPortalHost
            )
            debugLog("saveFailed providerKey=$resolvedProvider ssid='$cleanSsid' committed=false")
            return SaveLastCardOutcome(
                status = LastCardSaveResultStatus.FAILED,
                providerKey = resolvedProvider,
                ssid = cleanSsid,
                storedKey = keyName,
                skipReason = "shared_prefs_commit_returned_false",
                rejectedReason = LastCardSaveRejectedReason.COMMIT_FAILED,
                identitySource = identitySource
            )
        }
    }

    fun getLastCard(context: Context, ssid: String): LastProviderCard? {
        val appContext = context.applicationContext
        ensureListenerRegistered(appContext)
        ensureSchemaMigrated(appContext)

        val cleanSsid = cleanRawSsid(ssid)
        val providerKey = getProviderKey(cleanSsid)
        debugLog("getLastCard ssid='$cleanSsid' providerKey='$providerKey'")
        if (providerKey.isBlank()) return null

        return getLastCardByProvider(appContext, providerKey)
    }

    fun getLastCardByProvider(context: Context, providerKey: String): LastProviderCard? {
        val appContext = context.applicationContext
        ensureListenerRegistered(appContext)
        ensureSchemaMigrated(appContext)

        if (NetworkIdentityNormalizer.isPortalUrlOrHost(providerKey)) {
            debugLog("readSkipped reason=portal_host_not_allowed")
            return null
        }

        val normalizedKey = providerKey.trim().uppercase(Locale.ROOT)
        if (normalizedKey.isBlank()) {
            debugLog("readSkipped reason=blank_provider_key")
            return null
        }

        val sp = prefs(appContext)

        // Strict flat key read for exact isolated providerKey ONLY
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

        debugLog("readMiss source=prefs providerKey=$normalizedKey")
        return null
    }

    /**
     * Synchronous Quick-Menu lookup backed by `NetworkSessionRepository` first, then safe fallback.
     * Matches purely by unified `providerKey` (`last_card_code_<PROVIDER>`).
     */
    fun readQuickMenuCardSync(
        context: Context,
        vararg liveHints: String?,
        emitDiagnostics: Boolean = true
    ): LastCardLookupOutcome {
        val appContext = context.applicationContext
        ensureSchemaMigrated(appContext)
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
                    emitBubbleRefresh = true,
                    networkSessionProviderKey = identity.networkSessionProviderKey,
                    portalHostEvidence = identity.portalHostEvidence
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
                    emitBubbleRefresh = true,
                    networkSessionProviderKey = identity.networkSessionProviderKey,
                    portalHostEvidence = identity.portalHostEvidence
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
                emitBubbleRefresh = true,
                networkSessionProviderKey = identity.networkSessionProviderKey,
                portalHostEvidence = identity.portalHostEvidence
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
     * Full Quick-Menu lookup: reads verified `SharedPreferences` keys only.
     * Automatic Room fallback migration is intentionally disabled by default so unverified
     * `isAutoSubmitted` rows (e.g. Accessibility fill-only marks) never re-pollute isolated providers.
     */
    suspend fun loadLastCardForQuickMenu(
        context: Context,
        vararg liveHints: String?,
        emitDiagnostics: Boolean = true,
        allowRoomAutoMigration: Boolean = false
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
                    emitBubbleRefresh = true,
                    networkSessionProviderKey = syncOutcome.identity.networkSessionProviderKey,
                    portalHostEvidence = syncOutcome.identity.portalHostEvidence
                )
            }
            return syncOutcome
        }

        val providerKey = syncOutcome.identity.providerKey
        if (allowRoomAutoMigration && providerKey.isNotBlank()) {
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
                        migratedFromRoom = true,
                        networkSessionProviderKey = syncOutcome.identity.networkSessionProviderKey,
                        portalHostEvidence = syncOutcome.identity.portalHostEvidence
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
                emitBubbleRefresh = true,
                networkSessionProviderKey = syncOutcome.identity.networkSessionProviderKey,
                portalHostEvidence = syncOutcome.identity.portalHostEvidence
            )
        }
        return syncOutcome
    }

    /**
     * Explicit Room fallback helper. Requires `isAutoSubmitted == true`, non-blank `networkName`,
     * and exact matching `providerKey`. Not invoked automatically during Quick Menu reads.
     */
    suspend fun findRoomFallbackAndMigrate(
        context: Context,
        ssidOrProvider: String
    ): LastProviderCard? {
        val appContext = context.applicationContext
        ensureSchemaMigrated(appContext)
        if (NetworkIdentityNormalizer.isPortalUrlOrHost(ssidOrProvider)) return null

        val targetKey = getProviderKey(ssidOrProvider).ifBlank {
            ssidOrProvider.trim().uppercase(Locale.ROOT)
        }
        if (targetKey.isBlank()) return null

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
                    .putInt(KEY_SCHEMA_VERSION, CURRENT_SCHEMA_VERSION)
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
        val appContext = context.applicationContext
        val session = readActiveNetworkSession(appContext)
        if (session != null && session.isWifiConnected && !session.isSsidMissing) {
            val sessionSsid = cleanRawSsid(session.ssid)
            if (sessionSsid.isNotBlank()) return sessionSsid
        }
        val live = resolveCurrentWifiSsid(appContext)
        if (live.isNotBlank()) return live
        for (candidate in candidates) {
            val cleaned = cleanRawSsid(candidate)
            if (cleaned.isNotBlank()) return cleaned
        }
        return ""
    }

    fun cleanRawSsid(raw: String?): String {
        val cleaned = NetworkIdentityNormalizer.cleanSsid(raw)
        return if (cleaned == UNAVAILABLE_SSID_AR) "" else cleaned
    }

    private fun readActiveNetworkSession(appContext: Context): NetworkSession? {
        return KartiApplication.fromOrNull(appContext)
            ?.networkSessionRepository
            ?.currentSession
            ?.value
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
