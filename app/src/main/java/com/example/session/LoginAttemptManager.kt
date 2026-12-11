package com.example.session

import com.example.session.diagnostics.LoginDiagnosticStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/**
 * Thread-safe, standalone manager coordinating the state machine of portal login attempts.
 *
 * All transitions are scoped by [LoginAttempt.attemptId] so stale callbacks from a superseded
 * or cancelled attempt cannot mutate a newer attempt.
 * Concurrent [startAttempt] calls default to [ActiveAttemptPolicy.REJECT_NEW].
 */
class LoginAttemptManager(
    private val timeProvider: () -> Long = { System.currentTimeMillis() },
    private val attemptIdGenerator: () -> String = { UUID.randomUUID().toString() },
    private val providerKeyResolver: (String?) -> String = NetworkIdentityNormalizer::providerKey,
    private val cardMasker: (String) -> String = CardCodeRedactor::mask,
    val diagnosticStore: LoginDiagnosticStore = LoginDiagnosticStore(
        timeProvider = timeProvider,
        cardMasker = cardMasker
    ),
    private val maxHistorySize: Int = DEFAULT_MAX_HISTORY_SIZE
) {
    init {
        require(maxHistorySize > 0) { "maxHistorySize must be > 0" }
    }

    private val lock = Any()
    private val _currentAttempt = MutableStateFlow<LoginAttempt?>(null)
    val currentAttempt: StateFlow<LoginAttempt?> = _currentAttempt.asStateFlow()

    private val _attemptHistory = MutableStateFlow<List<LoginAttempt>>(emptyList())
    val attemptHistory: StateFlow<List<LoginAttempt>> = _attemptHistory.asStateFlow()

    fun startAttempt(
        session: NetworkSession,
        cardCode: String,
        mode: LoginMode,
        portalHost: String? = session.gatewayHost,
        cardId: Long? = null,
        policy: ActiveAttemptPolicy = ActiveAttemptPolicy.REJECT_NEW
    ): StartAttemptResult {
        val safeCardCode = SensitiveCardCode.from(cardCode)

        synchronized(lock) {
            val now = timeProvider()
            val active = _currentAttempt.value
            if (active != null && active.isActive) {
                when (policy) {
                    ActiveAttemptPolicy.REJECT_NEW -> {
                        return StartAttemptResult.Rejected(
                            activeAttemptId = active.attemptId,
                            reason = StartAttemptRejectionReason.ACTIVE_ATTEMPT_EXISTS
                        )
                    }

                    ActiveAttemptPolicy.CANCEL_CURRENT_AND_START_NEW -> {
                        finalizeCancelledLocked(active, now)
                    }
                }
            }

            val resolvedProviderKey = session.providerKey.ifBlank {
                providerKeyResolver(session.ssid)
            }
            val newAttempt = LoginAttempt(
                attemptId = attemptIdGenerator(),
                sessionId = session.sessionId,
                cardCode = safeCardCode,
                cardId = cardId,
                ssid = session.ssid,
                providerKey = resolvedProviderKey,
                portalHost = portalHost?.trim()?.takeIf { it.isNotBlank() },
                mode = mode,
                startedAt = now,
                state = LoginAttemptState.PREPARING
            )
            _currentAttempt.value = newAttempt
            return StartAttemptResult.Started(newAttempt)
        }
    }

    fun markLoadingPortal(
        attemptId: String,
        portalHost: String? = null
    ): Boolean = synchronized(lock) {
        val current = _currentAttempt.value ?: return false
        if (current.attemptId != attemptId) return false
        if (!current.state.canTransitionTo(LoginAttemptState.LOADING_PORTAL)) return false

        _currentAttempt.value = current.copy(
            state = LoginAttemptState.LOADING_PORTAL,
            portalHost = portalHost?.trim()?.takeIf { it.isNotBlank() } ?: current.portalHost
        )
        return true
    }

    fun markFormDetected(
        attemptId: String,
        formDetected: Boolean = true,
        codeFilled: Boolean = false
    ): Boolean = synchronized(lock) {
        val current = _currentAttempt.value ?: return false
        if (current.attemptId != attemptId) return false
        if (!current.state.canTransitionTo(LoginAttemptState.FORM_DETECTED)) return false

        _currentAttempt.value = current.copy(
            state = LoginAttemptState.FORM_DETECTED,
            formDetected = current.formDetected || formDetected,
            codeFilled = current.codeFilled || codeFilled
        )
        return true
    }

    fun markSubmitting(
        attemptId: String,
        codeFilled: Boolean = true,
        submitClicked: Boolean = true
    ): Boolean = synchronized(lock) {
        val current = _currentAttempt.value ?: return false
        if (current.attemptId != attemptId) return false
        if (!current.state.canTransitionTo(LoginAttemptState.SUBMITTING)) return false

        val now = timeProvider()
        _currentAttempt.value = current.copy(
            state = LoginAttemptState.SUBMITTING,
            submittedAt = current.submittedAt ?: now,
            codeFilled = current.codeFilled || codeFilled,
            submitClicked = current.submitClicked || submitClicked
        )
        return true
    }

    fun markVerifying(
        attemptId: String,
        movedAwayFromLogin: Boolean = false,
        internetCheckPassed: Boolean? = null
    ): Boolean = synchronized(lock) {
        val current = _currentAttempt.value ?: return false
        if (current.attemptId != attemptId) return false
        if (!current.state.canTransitionTo(LoginAttemptState.VERIFYING)) return false

        _currentAttempt.value = current.copy(
            state = LoginAttemptState.VERIFYING,
            movedAwayFromLogin = current.movedAwayFromLogin || movedAwayFromLogin,
            internetCheckPassed = internetCheckPassed ?: current.internetCheckPassed
        )
        return true
    }

    fun markNeedsUserAction(
        attemptId: String,
        reason: LoginFailureReason = LoginFailureReason.UNKNOWN,
        userMessage: String? = null
    ): Boolean = synchronized(lock) {
        val current = _currentAttempt.value ?: return false
        if (current.attemptId != attemptId) return false
        if (!current.state.canTransitionTo(LoginAttemptState.NEEDS_USER_ACTION)) return false

        val resolvedMessage = userMessage?.trim()?.takeIf { it.isNotBlank() }
            ?.let { current.cardCode.redactIn(it, cardMasker) }
            ?: PortalErrorClassifier.defaultMessageFor(reason)

        _currentAttempt.value = current.copy(
            state = LoginAttemptState.NEEDS_USER_ACTION,
            failureReason = reason,
            result = LoginResult.NeedsUserAction(
                reason = reason,
                userMessage = resolvedMessage
            )
        )
        return true
    }

    fun completeSuccess(
        attemptId: String,
        evidences: Set<LoginVerificationEvidence>,
        balanceText: String? = null,
        timeLeftText: String? = null,
        statusDetails: String? = null,
        portalHost: String? = null,
        internetCheckPassed: Boolean? = null
    ): Boolean = completeSuccessResult(
        attemptId = attemptId,
        evidences = evidences,
        balanceText = balanceText,
        timeLeftText = timeLeftText,
        statusDetails = statusDetails,
        portalHost = portalHost,
        internetCheckPassed = internetCheckPassed
    ) != null

    fun completeSuccessResult(
        attemptId: String,
        evidences: Set<LoginVerificationEvidence>,
        balanceText: String? = null,
        timeLeftText: String? = null,
        statusDetails: String? = null,
        portalHost: String? = null,
        internetCheckPassed: Boolean? = null
    ): LoginAttempt? = synchronized(lock) {
        if (evidences.isEmpty()) return null
        // Already-authenticated evidences alone never qualify as LoginResult.Success.
        if (evidences.all { it.name.startsWith("ALREADY_AUTHENTICATED_") }) return null

        val current = _currentAttempt.value ?: return null
        if (current.attemptId != attemptId) return null
        if (!current.state.canTransitionTo(LoginAttemptState.SUCCESS)) return null

        // In official SILENT mode, require at least one strong verification signal
        // (URL redirect alone is rejected as weak evidence).
        if (current.mode == LoginMode.SILENT && evidences.none { it in STRONG_SUCCESS_EVIDENCES }) {
            return null
        }

        val now = timeProvider()
        val resolvedHost = portalHost?.trim()?.takeIf { it.isNotBlank() } ?: current.portalHost
        val resolvedMovedAway = current.movedAwayFromLogin ||
            LoginVerificationEvidence.STATUS_URL_REDIRECT in evidences ||
            LoginVerificationEvidence.STATUS_PAGE_DOM in evidences
        val resolvedInternetOk = internetCheckPassed ?: if (
            LoginVerificationEvidence.REAL_INTERNET_CONFIRMED in evidences
        ) {
            true
        } else {
            current.internetCheckPassed
        }

        val result = LoginResult.Success(
            maskedCardCode = current.maskedCardCode,
            ssid = current.ssid,
            providerKey = current.providerKey,
            portalHost = resolvedHost,
            balanceText = balanceText?.trim()?.takeIf { it.isNotBlank() }
                ?.let { current.cardCode.redactIn(it, cardMasker) },
            timeLeftText = timeLeftText?.trim()?.takeIf { it.isNotBlank() }
                ?.let { current.cardCode.redactIn(it, cardMasker) },
            statusDetails = statusDetails?.trim()?.takeIf { it.isNotBlank() }
                ?.let { current.cardCode.redactIn(it, cardMasker) },
            evidences = evidences
        )

        val completed = current.copy(
            portalHost = resolvedHost,
            finishedAt = now,
            state = LoginAttemptState.SUCCESS,
            result = result,
            failureReason = null,
            balanceText = result.balanceText ?: current.balanceText,
            timeLeftText = result.timeLeftText ?: current.timeLeftText,
            movedAwayFromLogin = resolvedMovedAway,
            internetCheckPassed = resolvedInternetOk,
            evidences = evidences,
            alreadyAuthenticated = false,
            shouldSaveLastCard = true
        )
        _currentAttempt.value = completed
        recordTerminalAttemptLocked(completed)
        return completed
    }

    fun completeAlreadyAuthenticated(
        attemptId: String,
        evidences: Set<LoginVerificationEvidence>,
        balanceText: String? = null,
        timeLeftText: String? = null,
        statusDetails: String? = null,
        portalHost: String? = null,
        internetCheckPassed: Boolean? = null
    ): Boolean = completeAlreadyAuthenticatedResult(
        attemptId = attemptId,
        evidences = evidences,
        balanceText = balanceText,
        timeLeftText = timeLeftText,
        statusDetails = statusDetails,
        portalHost = portalHost,
        internetCheckPassed = internetCheckPassed
    ) != null

    fun completeAlreadyAuthenticatedResult(
        attemptId: String,
        evidences: Set<LoginVerificationEvidence>,
        balanceText: String? = null,
        timeLeftText: String? = null,
        statusDetails: String? = null,
        portalHost: String? = null,
        internetCheckPassed: Boolean? = null
    ): LoginAttempt? = synchronized(lock) {
        if (evidences.isEmpty()) return null
        val current = _currentAttempt.value ?: return null
        if (current.attemptId != attemptId) return null
        if (!current.state.canTransitionTo(LoginAttemptState.ALREADY_AUTHENTICATED)) return null

        val now = timeProvider()
        val resolvedHost = portalHost?.trim()?.takeIf { it.isNotBlank() } ?: current.portalHost
        val resolvedInternetOk = internetCheckPassed ?: if (
            LoginVerificationEvidence.ALREADY_AUTHENTICATED_INTERNET_ACCESS in evidences ||
            LoginVerificationEvidence.REAL_INTERNET_CONFIRMED in evidences
        ) {
            true
        } else {
            current.internetCheckPassed
        }

        val result = LoginResult.AlreadyAuthenticated(
            maskedCardCode = current.maskedCardCode,
            ssid = current.ssid,
            providerKey = current.providerKey,
            portalHost = resolvedHost,
            balanceText = balanceText?.trim()?.takeIf { it.isNotBlank() }
                ?.let { current.cardCode.redactIn(it, cardMasker) },
            timeLeftText = timeLeftText?.trim()?.takeIf { it.isNotBlank() }
                ?.let { current.cardCode.redactIn(it, cardMasker) },
            statusDetails = statusDetails?.trim()?.takeIf { it.isNotBlank() }
                ?.let { current.cardCode.redactIn(it, cardMasker) },
            evidences = evidences,
            cardSubmitted = false,
            shouldSaveLastCard = false
        )

        val completed = current.copy(
            portalHost = resolvedHost,
            submittedAt = null,
            finishedAt = now,
            state = LoginAttemptState.ALREADY_AUTHENTICATED,
            result = result,
            failureReason = null,
            balanceText = result.balanceText ?: current.balanceText,
            timeLeftText = result.timeLeftText ?: current.timeLeftText,
            submitClicked = false,
            movedAwayFromLogin = true,
            internetCheckPassed = resolvedInternetOk,
            evidences = evidences,
            alreadyAuthenticated = true,
            shouldSaveLastCard = false
        )
        _currentAttempt.value = completed
        recordTerminalAttemptLocked(completed, userMessage = ALREADY_AUTHENTICATED_REASON_AR)
        return completed
    }

    fun recordAlreadyAuthenticatedSession(
        session: NetworkSession,
        mode: LoginMode,
        evidences: Set<LoginVerificationEvidence>,
        cardCode: String? = null,
        portalHost: String? = session.gatewayHost,
        balanceText: String? = null,
        timeLeftText: String? = null,
        statusDetails: String? = null,
        internetCheckPassed: Boolean? = null,
        policy: ActiveAttemptPolicy = ActiveAttemptPolicy.REJECT_NEW
    ): StartAttemptResult {
        if (evidences.isEmpty()) {
            return StartAttemptResult.Rejected(
                activeAttemptId = _currentAttempt.value?.attemptId.orEmpty(),
                reason = StartAttemptRejectionReason.ACTIVE_ATTEMPT_EXISTS
            )
        }
        val cleanCode = cardCode?.trim().orEmpty()
        val safeCardCode = if (cleanCode.isNotEmpty()) {
            SensitiveCardCode.from(cleanCode)
        } else {
            SensitiveCardCode.empty()
        }

        synchronized(lock) {
            val now = timeProvider()
            val active = _currentAttempt.value
            if (active != null && active.isActive) {
                when (policy) {
                    ActiveAttemptPolicy.REJECT_NEW -> {
                        return StartAttemptResult.Rejected(
                            activeAttemptId = active.attemptId,
                            reason = StartAttemptRejectionReason.ACTIVE_ATTEMPT_EXISTS
                        )
                    }
                    ActiveAttemptPolicy.CANCEL_CURRENT_AND_START_NEW -> {
                        finalizeCancelledLocked(active, now)
                    }
                }
            }

            val resolvedProviderKey = session.providerKey.ifBlank {
                providerKeyResolver(session.ssid)
            }
            val resolvedHost = portalHost?.trim()?.takeIf { it.isNotBlank() }
            val resolvedInternetOk = internetCheckPassed ?: if (
                LoginVerificationEvidence.ALREADY_AUTHENTICATED_INTERNET_ACCESS in evidences ||
                LoginVerificationEvidence.REAL_INTERNET_CONFIRMED in evidences
            ) {
                true
            } else {
                null
            }
            val result = LoginResult.AlreadyAuthenticated(
                maskedCardCode = safeCardCode.masked,
                ssid = session.ssid,
                providerKey = resolvedProviderKey,
                portalHost = resolvedHost,
                balanceText = balanceText?.trim()?.takeIf { it.isNotBlank() }
                    ?.let { safeCardCode.redactIn(it, cardMasker) },
                timeLeftText = timeLeftText?.trim()?.takeIf { it.isNotBlank() }
                    ?.let { safeCardCode.redactIn(it, cardMasker) },
                statusDetails = statusDetails?.trim()?.takeIf { it.isNotBlank() }
                    ?.let { safeCardCode.redactIn(it, cardMasker) },
                evidences = evidences,
                cardSubmitted = false,
                shouldSaveLastCard = false
            )
            val completed = LoginAttempt(
                attemptId = attemptIdGenerator(),
                sessionId = session.sessionId,
                cardCode = safeCardCode,
                ssid = session.ssid,
                providerKey = resolvedProviderKey,
                portalHost = resolvedHost,
                mode = mode,
                startedAt = now,
                submittedAt = null,
                finishedAt = now,
                state = LoginAttemptState.ALREADY_AUTHENTICATED,
                result = result,
                failureReason = null,
                balanceText = result.balanceText,
                timeLeftText = result.timeLeftText,
                formDetected = false,
                codeFilled = false,
                submitClicked = false,
                movedAwayFromLogin = true,
                internetCheckPassed = resolvedInternetOk,
                evidences = evidences,
                alreadyAuthenticated = true,
                shouldSaveLastCard = false
            )
            _currentAttempt.value = completed
            recordTerminalAttemptLocked(completed, userMessage = ALREADY_AUTHENTICATED_REASON_AR)
            return StartAttemptResult.Started(completed)
        }
    }

    fun completeFailure(
        attemptId: String,
        reason: LoginFailureReason = LoginFailureReason.UNKNOWN,
        rawPortalMessage: String? = null,
        userMessage: String? = null,
        internetCheckPassed: Boolean? = null
    ): Boolean = completeFailureResult(
        attemptId = attemptId,
        reason = reason,
        rawPortalMessage = rawPortalMessage,
        userMessage = userMessage,
        internetCheckPassed = internetCheckPassed
    ) != null

    fun completeFailureResult(
        attemptId: String,
        reason: LoginFailureReason = LoginFailureReason.UNKNOWN,
        rawPortalMessage: String? = null,
        userMessage: String? = null,
        internetCheckPassed: Boolean? = null
    ): LoginAttempt? = synchronized(lock) {
        val current = _currentAttempt.value ?: return null
        if (current.attemptId != attemptId) return null
        if (!current.state.canTransitionTo(LoginAttemptState.FAILURE)) return null

        val now = timeProvider()
        val classified = PortalErrorClassifier.classifyFailure(
            explicitReason = reason,
            rawPortalMessage = rawPortalMessage,
            cardCodeToRedact = current.cardCode,
            cardMasker = cardMasker
        )
        val resolvedMessage = userMessage?.trim()?.takeIf { it.isNotBlank() }
            ?.let { current.cardCode.redactIn(it, cardMasker) }
            ?: classified.userMessage
        val sanitizedRaw = classified.sanitizedRawMessage.takeIf { it.isNotBlank() }

        val result = LoginResult.Failure(
            reason = classified.reason,
            userMessage = resolvedMessage,
            rawPortalMessage = sanitizedRaw,
            failedAtState = current.state
        )
        val completed = current.copy(
            finishedAt = now,
            state = LoginAttemptState.FAILURE,
            result = result,
            failureReason = classified.reason,
            internetCheckPassed = internetCheckPassed ?: current.internetCheckPassed
        )
        _currentAttempt.value = completed
        recordTerminalAttemptLocked(completed, resolvedMessage)
        return completed
    }

    fun cancelAttempt(attemptId: String? = null): Boolean = synchronized(lock) {
        val current = _currentAttempt.value ?: return false
        if (attemptId != null && current.attemptId != attemptId) return false
        if (!current.state.canTransitionTo(LoginAttemptState.CANCELLED)) return false

        finalizeCancelledLocked(current, timeProvider())
        return true
    }

    fun clearCurrent() {
        synchronized(lock) {
            val current = _currentAttempt.value
            if (current != null && current.isActive) {
                finalizeCancelledLocked(current, timeProvider())
            }
            _currentAttempt.value = null
        }
    }

    fun reset() {
        synchronized(lock) {
            _currentAttempt.value = null
            _attemptHistory.value = emptyList()
            diagnosticStore.clear()
        }
    }

    private fun finalizeCancelledLocked(active: LoginAttempt, now: Long) {
        val cancelled = active.copy(
            finishedAt = now,
            state = LoginAttemptState.CANCELLED,
            result = LoginResult.Cancelled,
            failureReason = LoginFailureReason.USER_CANCELLED
        )
        _currentAttempt.value = cancelled
        recordTerminalAttemptLocked(
            completed = cancelled,
            userMessage = PortalErrorClassifier.defaultMessageFor(LoginFailureReason.USER_CANCELLED)
        )
    }

    private fun recordTerminalAttemptLocked(
        completed: LoginAttempt,
        userMessage: String? = null
    ) {
        val updatedHistory = (_attemptHistory.value + completed).let { list ->
            if (list.size > maxHistorySize) list.takeLast(maxHistorySize) else list
        }
        _attemptHistory.value = updatedHistory
        diagnosticStore.record(completed, userMessage)
    }

    companion object {
        const val DEFAULT_MAX_HISTORY_SIZE: Int = 25
        const val ALREADY_AUTHENTICATED_REASON_AR: String = "الجلسة مسجلة مسبقاً ولم يتم إرسال الكرت"
        val STRONG_SUCCESS_EVIDENCES: Set<LoginVerificationEvidence> = setOf(
            LoginVerificationEvidence.STATUS_PAGE_DOM,
            LoginVerificationEvidence.LOGOUT_BUTTON_PRESENT,
            LoginVerificationEvidence.BALANCE_OR_TIME_EXTRACTED,
            LoginVerificationEvidence.REAL_INTERNET_CONFIRMED,
            LoginVerificationEvidence.COMBINED_SIGNALS
        )
    }
}
