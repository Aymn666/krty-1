package com.example.session

/**
 * Immutable snapshot representing the lifecycle and telemetry of a single portal login attempt.
 * Uses [SensitiveCardCode] and an explicit `toString()` override so raw card codes are never
 * exposed in logs, snapshots, or string representations.
 */
data class LoginAttempt(
    val attemptId: String,
    val sessionId: String,
    val cardCode: SensitiveCardCode,
    val cardId: Long? = null,
    val ssid: String,
    val providerKey: String,
    val portalHost: String? = null,
    val mode: LoginMode,
    val startedAt: Long,
    val submittedAt: Long? = null,
    val finishedAt: Long? = null,
    val state: LoginAttemptState,
    val result: LoginResult? = null,
    val failureReason: LoginFailureReason? = null,
    val balanceText: String? = null,
    val timeLeftText: String? = null,
    val formDetected: Boolean = false,
    val codeFilled: Boolean = false,
    val submitClicked: Boolean = false,
    val movedAwayFromLogin: Boolean = false,
    val internetCheckPassed: Boolean? = null,
    val evidences: Set<LoginVerificationEvidence> = emptySet(),
    val alreadyAuthenticated: Boolean = false,
    val shouldSaveLastCard: Boolean = true
) {
    val maskedCardCode: String
        get() = cardCode.masked

    val isTerminal: Boolean
        get() = state.isTerminal

    val isActive: Boolean
        get() = state.isActive

    val durationMs: Long?
        get() = finishedAt?.let { (it - startedAt).coerceAtLeast(0L) }

    override fun toString(): String {
        return "LoginAttempt(" +
            "attemptId='$attemptId', " +
            "sessionId='$sessionId', " +
            "maskedCardCode='$maskedCardCode', " +
            "cardId=$cardId, " +
            "ssid='$ssid', " +
            "providerKey='$providerKey', " +
            "portalHost=$portalHost, " +
            "mode=$mode, " +
            "state=$state, " +
            "failureReason=$failureReason, " +
            "startedAt=$startedAt, " +
            "submittedAt=$submittedAt, " +
            "finishedAt=$finishedAt, " +
            "formDetected=$formDetected, " +
            "codeFilled=$codeFilled, " +
            "submitClicked=$submitClicked, " +
            "movedAwayFromLogin=$movedAwayFromLogin, " +
            "internetCheckPassed=$internetCheckPassed, " +
            "alreadyAuthenticated=$alreadyAuthenticated, " +
            "shouldSaveLastCard=$shouldSaveLastCard" +
            ")"
    }
}
