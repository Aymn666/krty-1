package com.example.session.diagnostics

/**
 * Identity resolution source used by the "Last Card for This Network" feature.
 */
enum class LastCardIdentitySource {
    NETWORK_SESSION,
    ACTIVE_WIFI_QUERY,
    ATTEMPT_SNAPSHOT,
    LEGACY_FALLBACK,
    NONE
}

/**
 * Evidence proving real portal login success before saving Last Card.
 */
enum class LastCardSuccessEvidence {
    STATUS_PAGE,
    LOGOUT_CONTROL,
    BALANCE_DATA,
    INTERNET_ACCESS,
    UNKNOWN
}

/**
 * Structured reason when a Last Card save is rejected or suppressed.
 */
enum class LastCardSaveRejectedReason {
    NONE,
    LOGIN_INPUT_STILL_VISIBLE,
    PROVIDER_MISMATCH,
    NO_TRUSTED_SSID,
    NO_SUCCESS_EVIDENCE,
    PORTAL_ERROR_DETECTED,
    DUPLICATE_SAVE_SUPPRESSED,
    LEGACY_CACHE_CLEARED,
    NO_CARD_CODE,
    ALREADY_AUTHENTICATED_WITHOUT_SUBMIT,
    COMMIT_FAILED
}

/**
 * Result of resolving the network identity (SSID + unified providerKey) for Last Card read/save.
 */
data class LastCardIdentityResolution(
    val ssid: String = "",
    val providerKey: String = "",
    val source: LastCardIdentitySource = LastCardIdentitySource.NONE,
    val sessionId: String = "",
    val networkSessionProviderKey: String = "",
    val portalHostEvidence: String = "",
    val wasPortalHostUsedAsProvider: Boolean = false
)

/**
 * Storage source where a Last Card lookup result came from.
 */
enum class LastCardReadSource {
    SHARED_PREFERENCES,
    ROOM_MIGRATION,
    NONE
}

/**
 * Outcome of the most recent Last Card save attempt.
 */
enum class LastCardSaveResultStatus {
    SUCCESS,
    SKIPPED,
    FAILED,
    NONE
}

/**
 * Sanitized event categories captured for on-device inspection of the Last Card lifecycle.
 */
enum class LastCardDiagnosticEventType {
    LAST_CARD_SAVE_ATTEMPT,
    LAST_CARD_SAVE_SUCCESS,
    LAST_CARD_SAVE_FAILED,
    LAST_CARD_SAVE_REJECTED,
    LAST_CARD_SAVE_SKIPPED_NO_CODE,
    LAST_CARD_SAVE_SKIPPED_NO_NETWORK,
    LAST_CARD_SAVE_SKIPPED_ALREADY_AUTHENTICATED_NO_SUBMIT,
    LAST_CARD_READ_FOUND,
    LAST_CARD_READ_NOT_FOUND,
    LAST_CARD_ROOM_FALLBACK_FOUND,
    LAST_CARD_BUBBLE_REFRESH,
    LAST_CARD_CACHE_CLEARED_FOR_PROVIDER_ISOLATION_FIX
}

/**
 * Privacy-safe diagnostic event for Last Card lifecycle operations.
 * Never carries an unmasked card code.
 */
data class LastCardDiagnosticEvent(
    val timestamp: Long,
    val eventType: LastCardDiagnosticEventType,
    val ssid: String = "",
    val providerKey: String = "",
    val identitySource: LastCardIdentitySource = LastCardIdentitySource.NONE,
    val storedKey: String = "",
    val maskedCode: String = "",
    val readSource: LastCardReadSource = LastCardReadSource.NONE,
    val reason: String? = null,
    val portalHostEvidence: String = "",
    val successEvidence: LastCardSuccessEvidence = LastCardSuccessEvidence.UNKNOWN,
    val rejectedReason: LastCardSaveRejectedReason = LastCardSaveRejectedReason.NONE
)

/**
 * Privacy-safe snapshot summarizing current Last Card state for the Diagnostics UI.
 * Never carries an unmasked card code.
 */
data class LastCardDiagnosticSnapshot(
    val bubbleSsid: String = "",
    val bubbleProviderKey: String = "",
    val identitySource: LastCardIdentitySource = LastCardIdentitySource.NONE,
    val networkSessionProviderKey: String = "",
    val storageProviderKey: String = "",
    val portalHostEvidence: String = "",
    val wasPortalHostUsedAsProvider: Boolean = false,
    val storedKey: String = "",
    val hasStoredKey: Boolean = false,
    val cardFound: Boolean = false,
    val maskedCardCode: String = "",
    val lastSavedTimeMs: Long = 0L,
    val lastSavedSsid: String = "",
    val readSource: LastCardReadSource = LastCardReadSource.NONE,
    val buttonDisableReason: String = "لا يوجد كرت سابق لهذه الشبكة",
    val lastSaveResult: LastCardSaveResultStatus = LastCardSaveResultStatus.NONE,
    val lastSaveSkipReason: String? = null,
    val lastSaveProviderKey: String = "",
    val lastSaveStoredKey: String = "",
    val lastSaveMaskedCode: String = "",
    val successEvidence: LastCardSuccessEvidence = LastCardSuccessEvidence.UNKNOWN,
    val lastSaveRejectedReason: LastCardSaveRejectedReason = LastCardSaveRejectedReason.NONE,
    val lastSaveIdentitySource: LastCardIdentitySource = LastCardIdentitySource.NONE,
    val lastSaveIdentityNote: String = ""
)
