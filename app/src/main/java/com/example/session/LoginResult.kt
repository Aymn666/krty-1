package com.example.session

/**
 * Structured reason explaining why a portal login attempt failed or required manual intervention.
 */
enum class LoginFailureReason {
    INVALID_CARD,
    EXPIRED_CARD,
    NO_BALANCE,
    TIME_EXHAUSTED,
    ALREADY_IN_USE,
    FORM_NOT_FOUND,
    SUBMIT_BUTTON_NOT_FOUND,
    PORTAL_UNREACHABLE,
    TIMEOUT,
    UNVERIFIED_AFTER_SUBMIT,
    CONNECTED_NO_INTERNET,
    USER_CANCELLED,
    UNKNOWN
}

/**
 * Objective verification signal proving a portal login actually succeeded.
 */
enum class LoginVerificationEvidence {
    STATUS_PAGE_DOM,
    LOGOUT_BUTTON_PRESENT,
    STATUS_URL_REDIRECT,
    BALANCE_OR_TIME_EXTRACTED,
    REAL_INTERNET_CONFIRMED,
    COMBINED_SIGNALS,
    ALREADY_AUTHENTICATED_STATUS_PAGE,
    ALREADY_AUTHENTICATED_LOGOUT_CONTROL,
    ALREADY_AUTHENTICATED_BALANCE_FOUND,
    ALREADY_AUTHENTICATED_NETWORK_VALIDATED,
    ALREADY_AUTHENTICATED_INTERNET_ACCESS
}

/**
 * Typed outcome of a portal login attempt.
 */
sealed interface LoginResult {

    data class Success(
        val maskedCardCode: String,
        val ssid: String,
        val providerKey: String,
        val portalHost: String? = null,
        val balanceText: String? = null,
        val timeLeftText: String? = null,
        val statusDetails: String? = null,
        val evidences: Set<LoginVerificationEvidence>
    ) : LoginResult {
        init {
            require(evidences.isNotEmpty()) {
                "LoginResult.Success requires at least one verified evidence."
            }
        }
    }

    data class AlreadyAuthenticated(
        val maskedCardCode: String,
        val ssid: String,
        val providerKey: String,
        val portalHost: String? = null,
        val balanceText: String? = null,
        val timeLeftText: String? = null,
        val statusDetails: String? = null,
        val evidences: Set<LoginVerificationEvidence>,
        val cardSubmitted: Boolean = false,
        val shouldSaveLastCard: Boolean = false
    ) : LoginResult {
        init {
            require(evidences.isNotEmpty()) {
                "LoginResult.AlreadyAuthenticated requires at least one verified evidence."
            }
        }
    }

    data class Failure(
        val reason: LoginFailureReason,
        val userMessage: String,
        val rawPortalMessage: String? = null,
        val failedAtState: LoginAttemptState
    ) : LoginResult

    data class NeedsUserAction(
        val reason: LoginFailureReason,
        val userMessage: String
    ) : LoginResult

    data object Cancelled : LoginResult
}
