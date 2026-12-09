package com.example.session

/**
 * Execution channel used for a portal login attempt.
 */
enum class LoginMode {
    SILENT,
    PREVIEW,
    ACCESSIBILITY
}

/**
 * Finite state machine for a single portal login attempt.
 *
 * Strictly enforces that filling or clicking submit ([FORM_DETECTED], [SUBMITTING])
 * can never transition directly to [SUCCESS] without passing through [VERIFYING]
 * (or verified completion after [NEEDS_USER_ACTION]).
 */
enum class LoginAttemptState(
    val recommendedTimeoutMs: Long = 0L
) {
    IDLE,
    PREPARING,
    LOADING_PORTAL(recommendedTimeoutMs = 15_000L),
    FORM_DETECTED(recommendedTimeoutMs = 5_000L),
    SUBMITTING(recommendedTimeoutMs = 10_000L),
    VERIFYING(recommendedTimeoutMs = 15_000L),
    SUCCESS,
    ALREADY_AUTHENTICATED,
    FAILURE,
    NEEDS_USER_ACTION,
    CANCELLED;

    val isTerminal: Boolean
        get() = this == SUCCESS ||
            this == ALREADY_AUTHENTICATED ||
            this == FAILURE ||
            this == CANCELLED

    val isActive: Boolean
        get() = this != IDLE && !isTerminal

    fun canTransitionTo(next: LoginAttemptState): Boolean {
        if (isTerminal || this == next) return false
        return when (this) {
            IDLE -> next == PREPARING || next == CANCELLED
            PREPARING -> next == LOADING_PORTAL ||
                next == FORM_DETECTED ||
                next == ALREADY_AUTHENTICATED ||
                next == NEEDS_USER_ACTION ||
                next == FAILURE ||
                next == CANCELLED
            LOADING_PORTAL -> next == FORM_DETECTED ||
                next == SUBMITTING ||
                next == VERIFYING ||
                next == ALREADY_AUTHENTICATED ||
                next == NEEDS_USER_ACTION ||
                next == FAILURE ||
                next == CANCELLED
            FORM_DETECTED -> next == SUBMITTING ||
                next == NEEDS_USER_ACTION ||
                next == FAILURE ||
                next == CANCELLED
            SUBMITTING -> next == VERIFYING ||
                next == NEEDS_USER_ACTION ||
                next == FAILURE ||
                next == CANCELLED
            VERIFYING -> next == SUCCESS ||
                next == ALREADY_AUTHENTICATED ||
                next == NEEDS_USER_ACTION ||
                next == FAILURE ||
                next == CANCELLED
            NEEDS_USER_ACTION -> next == LOADING_PORTAL ||
                next == FORM_DETECTED ||
                next == SUBMITTING ||
                next == VERIFYING ||
                next == SUCCESS ||
                next == ALREADY_AUTHENTICATED ||
                next == FAILURE ||
                next == CANCELLED
            SUCCESS, ALREADY_AUTHENTICATED, FAILURE, CANCELLED -> false
        }
    }
}
