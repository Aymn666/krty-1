package com.example.session.diagnostics

import com.example.session.LoginAttemptState
import com.example.session.LoginMode

/**
 * Shadow Mode lifecycle and safety event categories for [com.example.service.SilentPortalLoginService]
 * observation via [com.example.session.LoginAttemptManager].
 */
enum class SilentLoginShadowEventType {
    ATTEMPT_STARTED,
    START_REJECTED_ACTIVE_ATTEMPT,
    LOADING_PORTAL,
    FORM_DETECTED,
    CODE_FILLED,
    SUBMITTING,
    VERIFYING,
    SUCCESS_OBSERVED,
    SUCCESS_OBSERVED_WITH_WEAK_EVIDENCE,
    ALREADY_AUTHENTICATED_DETECTED,
    CARD_NOT_SUBMITTED,
    LAST_CARD_SAVE_SKIPPED_ALREADY_AUTHENTICATED_NO_SUBMIT,
    BALANCE_EXTRACTED,
    BALANCE_NOT_AVAILABLE,
    FAILURE_OBSERVED,
    NEEDS_USER_ACTION_OBSERVED,
    CANCELLED_OBSERVED,
    STALE_CALLBACK_REJECTED,
    TERMINAL_CALLBACK_IGNORED,
    LAST_CARD_SAVE_FAILED,
    SHADOW_SKIPPED,
    SHADOW_ERROR_CONTAINED
}

/**
 * Privacy-safe, sanitized diagnostic event representing a single observation
 * of a portal login attempt.
 */
data class SilentLoginShadowEvent(
    val timestamp: Long,
    val eventType: SilentLoginShadowEventType,
    val shortAttemptId: String = "-",
    val shortSessionId: String = "-",
    val ssid: String = "",
    val providerKey: String = "",
    val loginMode: String = LoginMode.SILENT.name,
    val state: String = LoginAttemptState.IDLE.name,
    val portalHost: String = "",
    val maskedCardCode: String = "",
    val formDetected: Boolean = false,
    val codeFilled: Boolean = false,
    val submitClicked: Boolean = false,
    val movedAwayFromLogin: Boolean = false,
    val internetCheckPassed: Boolean? = null,
    val verificationEvidences: List<String> = emptyList(),
    val failureReason: String? = null,
    val finalResult: String? = null,
    val reason: String? = null,
    val isWeakEvidenceSuccess: Boolean = false,
    val balanceSummary: String = "",
    val alreadyAuthenticated: Boolean = false,
    val shouldSaveLastCard: Boolean = true
)

/**
 * Redacted, read-only snapshot of the latest observed silent/preview login attempt.
 */
data class SilentLoginShadowSnapshot(
    val monitoringMode: String = "Shadow Mode",
    val controlsLogin: Boolean = false,
    val officialResultSource: String = "-",
    val shortAttemptId: String = "-",
    val shortSessionId: String = "-",
    val ssid: String = "",
    val providerKey: String = "",
    val loginMode: String = LoginMode.SILENT.name,
    val state: String = LoginAttemptState.IDLE.name,
    val portalHost: String = "",
    val startedAtMs: Long = 0L,
    val submittedAtMs: Long = 0L,
    val finishedAtMs: Long = 0L,
    val formDetected: Boolean = false,
    val codeFilled: Boolean = false,
    val submitClicked: Boolean = false,
    val movedAwayFromLogin: Boolean = false,
    val internetCheckPassed: Boolean? = null,
    val verificationEvidences: List<String> = emptyList(),
    val failureReason: String = "",
    val finalResult: String = "",
    val maskedCardCode: String = "",
    val isWeakEvidenceSuccess: Boolean = false,
    val balanceSummary: String = "",
    val balanceSource: String = "-",
    val saveLastCardResult: String = "-",
    val finalSideEffectsExecuted: Boolean = false,
    val duplicateTerminalCallbacksIgnored: Int = 0,
    val lastUpdatedAtMs: Long = 0L,
    val alreadyAuthenticated: Boolean = false,
    val shouldSaveLastCard: Boolean = true,
    val reason: String = ""
)
