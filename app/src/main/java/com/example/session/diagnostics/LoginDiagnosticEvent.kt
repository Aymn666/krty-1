package com.example.session.diagnostics

import com.example.session.LoginAttemptState
import com.example.session.LoginFailureReason
import com.example.session.LoginMode

/**
 * Sanitized diagnostic record for a completed/cancelled portal login attempt.
 * Never stores raw card codes, cookies, full HTML, or URL query parameters.
 */
data class LoginDiagnosticEvent(
    val attemptId: String,
    val sessionId: String,
    val timestamp: Long,
    val providerKey: String,
    val ssid: String,
    val portalHost: String? = null,
    val mode: LoginMode,
    val finalState: LoginAttemptState,
    val formDetected: Boolean,
    val codeFilled: Boolean,
    val submitClicked: Boolean,
    val movedAwayFromLogin: Boolean,
    val internetCheckPassed: Boolean? = null,
    val failureReason: LoginFailureReason? = null,
    val userMessage: String? = null,
    val maskedCardCode: String,
    val alreadyAuthenticated: Boolean = false,
    val shouldSaveLastCard: Boolean = true
)
