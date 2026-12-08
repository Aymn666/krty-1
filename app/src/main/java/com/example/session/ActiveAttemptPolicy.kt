package com.example.session

/**
 * Policy governing how [LoginAttemptManager.startAttempt] handles an already-active attempt.
 */
enum class ActiveAttemptPolicy {
    REJECT_NEW,
    CANCEL_CURRENT_AND_START_NEW
}

enum class StartAttemptRejectionReason {
    ACTIVE_ATTEMPT_EXISTS
}

/**
 * Structured outcome returned by [LoginAttemptManager.startAttempt].
 * Rejection outcomes never contain raw or masked card codes.
 */
sealed interface StartAttemptResult {
    data class Started(val attempt: LoginAttempt) : StartAttemptResult

    data class Rejected(
        val activeAttemptId: String,
        val reason: StartAttemptRejectionReason
    ) : StartAttemptResult
}
