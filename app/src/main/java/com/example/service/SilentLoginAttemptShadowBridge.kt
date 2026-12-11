package com.example.service

import android.content.Context
import android.util.Log
import com.example.BuildConfig
import com.example.KartiApplication
import com.example.session.ActiveAttemptPolicy
import com.example.session.CardCodeRedactor
import com.example.session.LoginAttempt
import com.example.session.LoginAttemptManager
import com.example.session.LoginAttemptState
import com.example.session.LoginFailureReason
import com.example.session.LoginMode
import com.example.session.LoginResult
import com.example.session.LoginVerificationEvidence
import com.example.session.NetworkIdentityNormalizer
import com.example.session.NetworkSession
import com.example.session.NetworkSessionRepository
import com.example.session.PortalErrorClassifier
import com.example.session.SensitiveCardCode
import com.example.session.StartAttemptResult
import com.example.session.diagnostics.SilentLoginShadowDiagnosticStore
import com.example.session.diagnostics.SilentLoginShadowEvent
import com.example.session.diagnostics.SilentLoginShadowEventType
import java.util.Locale

/**
 * Shadow Mode bridge linking [SilentPortalLoginService] lifecycle observations to the single
 * [KartiApplication.loginAttemptManager] and [KartiApplication.silentLoginShadowDiagnosticStore].
 *
 * Guarantees:
 * - Strictly observational: NEVER controls login success/failure, WebView navigation,
 *   notifications, LastCardByProviderStore, CardDispatchCoordinator, or Room.
 * - Enforces [ActiveAttemptPolicy.REJECT_NEW] cleanly: rejected starts get `shadowAttemptId = null`
 *   and never cancel an active shadow attempt or interrupt the production service.
 * - Contains all exceptions via `runCatching` and records `SHADOW_ERROR_CONTAINED` safely.
 * - Isolates stale/duplicate callbacks using both `serviceAttemptSeq` and `shadowAttemptId`.
 */
internal object SilentLoginAttemptShadowBridge {

    private const val LOG_TAG = "SILENT_LOGIN_SHADOW"

    data class ShadowAttemptHandle(
        val serviceAttemptSeq: Long,
        val shadowAttemptId: String? = null,
        val rejectedByPolicy: Boolean = false,
        val skippedReason: String? = null
    )

    data class OfficialOutcomeTransition(
        val accepted: Boolean,
        val attempt: LoginAttempt? = null,
        val result: LoginResult? = null,
        val rejectedAsDuplicateOrStale: Boolean = false
    )

    data class ShadowDependencies(
        val manager: LoginAttemptManager,
        val sessionRepository: NetworkSessionRepository,
        val diagnosticStore: SilentLoginShadowDiagnosticStore
    )

    fun resolveDependenciesOrNull(
        context: Context?,
        fallbackDiagnosticStore: SilentLoginShadowDiagnosticStore? = null,
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ): ShadowDependencies? {
        val app = KartiApplication.fromOrNull(context)
        if (app == null) {
            val contextType = context?.applicationContext?.javaClass?.simpleName ?: "null"
            logger("shadow_skipped reason=unexpected_context contextType=$contextType")
            runCatching {
                fallbackDiagnosticStore?.recordEvent(
                    SilentLoginShadowEvent(
                        timestamp = timeProvider(),
                        eventType = SilentLoginShadowEventType.SHADOW_SKIPPED,
                        reason = "unexpected_context"
                    )
                )
            }
            return null
        }
        return ShadowDependencies(
            manager = app.loginAttemptManager,
            sessionRepository = app.networkSessionRepository,
            diagnosticStore = app.silentLoginShadowDiagnosticStore
        )
    }

    fun onAttemptStarted(
        context: Context?,
        serviceAttemptSeq: Long,
        cardCode: String,
        fixedSsid: String = "",
        fixedProviderKey: String = "",
        portalUrlOrHost: String? = null,
        mode: LoginMode = LoginMode.SILENT,
        fallbackDiagnosticStore: SilentLoginShadowDiagnosticStore? = null,
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ): ShadowAttemptHandle {
        val deps = resolveDependenciesOrNull(
            context = context,
            fallbackDiagnosticStore = fallbackDiagnosticStore,
            timeProvider = timeProvider,
            logger = logger
        ) ?: return ShadowAttemptHandle(
            serviceAttemptSeq = serviceAttemptSeq,
            shadowAttemptId = null,
            skippedReason = "unexpected_context"
        )
        return onAttemptStartedWithDeps(
            deps = deps,
            serviceAttemptSeq = serviceAttemptSeq,
            cardCode = cardCode,
            fixedSsid = fixedSsid,
            fixedProviderKey = fixedProviderKey,
            portalUrlOrHost = portalUrlOrHost,
            mode = mode,
            timeProvider = timeProvider,
            logger = logger
        )
    }

    fun onAttemptStartedWithDeps(
        deps: ShadowDependencies,
        serviceAttemptSeq: Long,
        cardCode: String,
        fixedSsid: String = "",
        fixedProviderKey: String = "",
        portalUrlOrHost: String? = null,
        mode: LoginMode = LoginMode.SILENT,
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ): ShadowAttemptHandle {
        return runCatching {
            val cleanCode = cardCode.trim()
            if (cleanCode.isEmpty()) {
                deps.diagnosticStore.recordEvent(
                    SilentLoginShadowEvent(
                        timestamp = timeProvider(),
                        eventType = SilentLoginShadowEventType.SHADOW_SKIPPED,
                        loginMode = mode.name,
                        reason = "blank_card_code"
                    )
                )
                return@runCatching ShadowAttemptHandle(
                    serviceAttemptSeq = serviceAttemptSeq,
                    shadowAttemptId = null,
                    skippedReason = "blank_card_code"
                )
            }

            val session = resolveSessionForAttemptStart(
                repositorySession = deps.sessionRepository.currentSession.value,
                fixedSsid = fixedSsid,
                fixedProviderKey = fixedProviderKey,
                portalUrlOrHost = portalUrlOrHost
            )
            val safeHost = SilentLoginShadowDiagnosticStore.sanitizePortalHost(portalUrlOrHost)
                .ifBlank { SilentLoginShadowDiagnosticStore.sanitizePortalHost(session.gatewayHost) }
                .ifBlank { null }

            when (
                val result = deps.manager.startAttempt(
                    session = session,
                    cardCode = cleanCode,
                    mode = mode,
                    portalHost = safeHost,
                    policy = ActiveAttemptPolicy.REJECT_NEW
                )
            ) {
                is StartAttemptResult.Started -> {
                    val attempt = result.attempt
                    deps.diagnosticStore.updateSnapshotFromAttempt(attempt)
                    deps.diagnosticStore.recordEvent(
                        event = buildEvent(
                            timestamp = attempt.startedAt,
                            type = SilentLoginShadowEventType.ATTEMPT_STARTED,
                            attempt = attempt
                        ),
                        secretCardCode = cleanCode
                    )
                    logger(
                        "attempt_started id=${SilentLoginShadowDiagnosticStore.shortenId(attempt.attemptId)} " +
                            "provider=${attempt.providerKey}"
                    )
                    ShadowAttemptHandle(
                        serviceAttemptSeq = serviceAttemptSeq,
                        shadowAttemptId = attempt.attemptId,
                        rejectedByPolicy = false
                    )
                }

                is StartAttemptResult.Rejected -> {
                    deps.diagnosticStore.recordEvent(
                        event = SilentLoginShadowEvent(
                            timestamp = timeProvider(),
                            eventType = SilentLoginShadowEventType.START_REJECTED_ACTIVE_ATTEMPT,
                            shortAttemptId = SilentLoginShadowDiagnosticStore.shortenId(result.activeAttemptId),
                            shortSessionId = SilentLoginShadowDiagnosticStore.shortenId(session.sessionId),
                            ssid = session.ssid,
                            providerKey = session.providerKey,
                            loginMode = mode.name,
                            state = deps.manager.currentAttempt.value?.state?.name ?: LoginAttemptState.IDLE.name,
                            portalHost = safeHost.orEmpty(),
                            maskedCardCode = CardCodeRedactor.mask(cleanCode),
                            reason = result.reason.name
                        ),
                        secretCardCode = cleanCode
                    )
                    logger(
                        "start_rejected activeId=${SilentLoginShadowDiagnosticStore.shortenId(result.activeAttemptId)} " +
                            "reason=${result.reason.name}"
                    )
                    ShadowAttemptHandle(
                        serviceAttemptSeq = serviceAttemptSeq,
                        shadowAttemptId = null,
                        rejectedByPolicy = true
                    )
                }
            }
        }.getOrElse { error ->
            containError(deps, "onAttemptStarted", error, timeProvider, logger)
            ShadowAttemptHandle(
                serviceAttemptSeq = serviceAttemptSeq,
                shadowAttemptId = null,
                skippedReason = "shadow_error_contained"
            )
        }
    }

    fun onLoadingPortal(
        context: Context?,
        handle: ShadowAttemptHandle?,
        currentServiceAttemptSeq: Long,
        portalUrlOrHost: String? = null,
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ) {
        val deps = resolveDependenciesOrNull(context, logger = logger) ?: return
        onLoadingPortalWithDeps(deps, handle, currentServiceAttemptSeq, portalUrlOrHost, timeProvider, logger)
    }

    fun onLoadingPortalWithDeps(
        deps: ShadowDependencies,
        handle: ShadowAttemptHandle?,
        currentServiceAttemptSeq: Long,
        portalUrlOrHost: String? = null,
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ) {
        runCatching {
            val current = validateBoundAttempt(
                deps = deps,
                handle = handle,
                currentServiceAttemptSeq = currentServiceAttemptSeq,
                stage = "loading_portal",
                timeProvider = timeProvider
            ) ?: return@runCatching

            val safeHost = SilentLoginShadowDiagnosticStore.sanitizePortalHost(portalUrlOrHost).ifBlank { null }
            val transitioned = deps.manager.markLoadingPortal(current.attemptId, portalHost = safeHost)
            if (transitioned) {
                val updated = deps.manager.currentAttempt.value ?: return@runCatching
                deps.diagnosticStore.updateSnapshotFromAttempt(updated)
                deps.diagnosticStore.recordEvent(
                    buildEvent(
                        timestamp = timeProvider(),
                        type = SilentLoginShadowEventType.LOADING_PORTAL,
                        attempt = updated
                    )
                )
            }
        }.onFailure { error ->
            containError(deps, "onLoadingPortal", error, timeProvider, logger)
        }
    }

    fun onFormDetectedAndFilled(
        context: Context?,
        handle: ShadowAttemptHandle?,
        currentServiceAttemptSeq: Long,
        formDetected: Boolean = true,
        codeFilled: Boolean = true,
        portalUrlOrHost: String? = null,
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ) {
        val deps = resolveDependenciesOrNull(context, logger = logger) ?: return
        onFormDetectedAndFilledWithDeps(
            deps = deps,
            handle = handle,
            currentServiceAttemptSeq = currentServiceAttemptSeq,
            formDetected = formDetected,
            codeFilled = codeFilled,
            portalUrlOrHost = portalUrlOrHost,
            timeProvider = timeProvider,
            logger = logger
        )
    }

    fun onFormDetectedAndFilledWithDeps(
        deps: ShadowDependencies,
        handle: ShadowAttemptHandle?,
        currentServiceAttemptSeq: Long,
        formDetected: Boolean = true,
        codeFilled: Boolean = true,
        portalUrlOrHost: String? = null,
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ) {
        runCatching {
            val current = validateBoundAttempt(
                deps = deps,
                handle = handle,
                currentServiceAttemptSeq = currentServiceAttemptSeq,
                stage = "form_detected",
                timeProvider = timeProvider
            ) ?: return@runCatching

            val safeHost = SilentLoginShadowDiagnosticStore.sanitizePortalHost(portalUrlOrHost)
            val alreadyInFormState = current.state == LoginAttemptState.FORM_DETECTED
            val transitioned = if (alreadyInFormState) {
                false
            } else {
                deps.manager.markFormDetected(
                    attemptId = current.attemptId,
                    formDetected = formDetected,
                    codeFilled = codeFilled
                )
            }
            if (transitioned) {
                val updated = deps.manager.currentAttempt.value ?: return@runCatching
                val effectiveHost = safeHost.ifBlank { updated.portalHost.orEmpty() }
                deps.diagnosticStore.updateSnapshotFromAttempt(updated)
                val now = timeProvider()
                if (formDetected) {
                    deps.diagnosticStore.recordEvent(
                        buildEvent(
                            timestamp = now,
                            type = SilentLoginShadowEventType.FORM_DETECTED,
                            attempt = updated,
                            portalHostOverride = effectiveHost
                        )
                    )
                }
                if (codeFilled) {
                    deps.diagnosticStore.recordEvent(
                        buildEvent(
                            timestamp = now,
                            type = SilentLoginShadowEventType.CODE_FILLED,
                            attempt = updated,
                            portalHostOverride = effectiveHost
                        )
                    )
                }
            }
        }.onFailure { error ->
            containError(deps, "onFormDetectedAndFilled", error, timeProvider, logger)
        }
    }

    fun onSubmitting(
        context: Context?,
        handle: ShadowAttemptHandle?,
        currentServiceAttemptSeq: Long,
        portalUrlOrHost: String? = null,
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ) {
        val deps = resolveDependenciesOrNull(context, logger = logger) ?: return
        onSubmittingWithDeps(deps, handle, currentServiceAttemptSeq, portalUrlOrHost, timeProvider, logger)
    }

    fun onSubmittingWithDeps(
        deps: ShadowDependencies,
        handle: ShadowAttemptHandle?,
        currentServiceAttemptSeq: Long,
        portalUrlOrHost: String? = null,
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ) {
        runCatching {
            val current = validateBoundAttempt(
                deps = deps,
                handle = handle,
                currentServiceAttemptSeq = currentServiceAttemptSeq,
                stage = "submitting",
                timeProvider = timeProvider
            ) ?: return@runCatching

            val transitioned = deps.manager.markSubmitting(
                attemptId = current.attemptId,
                codeFilled = true,
                submitClicked = true
            )
            if (transitioned) {
                val updated = deps.manager.currentAttempt.value ?: return@runCatching
                val effectiveHost = SilentLoginShadowDiagnosticStore.sanitizePortalHost(portalUrlOrHost)
                    .ifBlank { updated.portalHost.orEmpty() }
                deps.diagnosticStore.updateSnapshotFromAttempt(updated)
                deps.diagnosticStore.recordEvent(
                    buildEvent(
                        timestamp = timeProvider(),
                        type = SilentLoginShadowEventType.SUBMITTING,
                        attempt = updated,
                        portalHostOverride = effectiveHost
                    )
                )
            }
        }.onFailure { error ->
            containError(deps, "onSubmitting", error, timeProvider, logger)
        }
    }

    fun onVerifying(
        context: Context?,
        handle: ShadowAttemptHandle?,
        currentServiceAttemptSeq: Long,
        movedAwayFromLogin: Boolean = false,
        internetCheckPassed: Boolean? = null,
        portalUrlOrHost: String? = null,
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ) {
        val deps = resolveDependenciesOrNull(context, logger = logger) ?: return
        onVerifyingWithDeps(
            deps = deps,
            handle = handle,
            currentServiceAttemptSeq = currentServiceAttemptSeq,
            movedAwayFromLogin = movedAwayFromLogin,
            internetCheckPassed = internetCheckPassed,
            portalUrlOrHost = portalUrlOrHost,
            timeProvider = timeProvider,
            logger = logger
        )
    }

    fun onVerifyingWithDeps(
        deps: ShadowDependencies,
        handle: ShadowAttemptHandle?,
        currentServiceAttemptSeq: Long,
        movedAwayFromLogin: Boolean = false,
        internetCheckPassed: Boolean? = null,
        portalUrlOrHost: String? = null,
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ) {
        runCatching {
            val current = validateBoundAttempt(
                deps = deps,
                handle = handle,
                currentServiceAttemptSeq = currentServiceAttemptSeq,
                stage = "verifying",
                timeProvider = timeProvider
            ) ?: return@runCatching

            // Never jump directly from FORM_DETECTED to VERIFYING; only SUBMITTING, LOADING_PORTAL (MAC auto-login), or NEEDS_USER_ACTION.
            if (current.state == LoginAttemptState.FORM_DETECTED || current.state == LoginAttemptState.PREPARING) {
                return@runCatching
            }

            val transitioned = deps.manager.markVerifying(
                attemptId = current.attemptId,
                movedAwayFromLogin = movedAwayFromLogin,
                internetCheckPassed = internetCheckPassed
            )
            if (transitioned) {
                val updated = deps.manager.currentAttempt.value ?: return@runCatching
                val effectiveHost = SilentLoginShadowDiagnosticStore.sanitizePortalHost(portalUrlOrHost)
                    .ifBlank { updated.portalHost.orEmpty() }
                deps.diagnosticStore.updateSnapshotFromAttempt(updated)
                deps.diagnosticStore.recordEvent(
                    buildEvent(
                        timestamp = timeProvider(),
                        type = SilentLoginShadowEventType.VERIFYING,
                        attempt = updated,
                        portalHostOverride = effectiveHost
                    )
                )
            }
        }.onFailure { error ->
            containError(deps, "onVerifying", error, timeProvider, logger)
        }
    }

    fun onSuccessObserved(
        context: Context?,
        handle: ShadowAttemptHandle?,
        currentServiceAttemptSeq: Long,
        portalUrlOrHost: String? = null,
        balanceText: String = "",
        timeLeftText: String = "",
        statusDetails: String = "",
        hasStatusPageDom: Boolean = false,
        hasLogoutControl: Boolean = false,
        hasBalanceData: Boolean = false,
        isKnownSuccessUrl: Boolean = false,
        internetCheckPassed: Boolean? = null,
        cardCodeToRedact: String = "",
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ) {
        val deps = resolveDependenciesOrNull(context, logger = logger) ?: return
        onSuccessObservedWithDeps(
            deps = deps,
            handle = handle,
            currentServiceAttemptSeq = currentServiceAttemptSeq,
            portalUrlOrHost = portalUrlOrHost,
            balanceText = balanceText,
            timeLeftText = timeLeftText,
            statusDetails = statusDetails,
            hasStatusPageDom = hasStatusPageDom,
            hasLogoutControl = hasLogoutControl,
            hasBalanceData = hasBalanceData,
            isKnownSuccessUrl = isKnownSuccessUrl,
            internetCheckPassed = internetCheckPassed,
            cardCodeToRedact = cardCodeToRedact,
            timeProvider = timeProvider,
            logger = logger
        )
    }

    fun onSuccessObservedWithDeps(
        deps: ShadowDependencies,
        handle: ShadowAttemptHandle?,
        currentServiceAttemptSeq: Long,
        portalUrlOrHost: String? = null,
        balanceText: String = "",
        timeLeftText: String = "",
        statusDetails: String = "",
        hasStatusPageDom: Boolean = false,
        hasLogoutControl: Boolean = false,
        hasBalanceData: Boolean = false,
        isKnownSuccessUrl: Boolean = false,
        internetCheckPassed: Boolean? = null,
        cardCodeToRedact: String = "",
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ) {
        runCatching {
            val current = validateBoundAttempt(
                deps = deps,
                handle = handle,
                currentServiceAttemptSeq = currentServiceAttemptSeq,
                stage = "success",
                timeProvider = timeProvider
            ) ?: return@runCatching

            val safeHost = SilentLoginShadowDiagnosticStore.sanitizePortalHost(portalUrlOrHost).ifBlank { null }
            val evidences = buildSet {
                if (hasStatusPageDom) add(LoginVerificationEvidence.STATUS_PAGE_DOM)
                if (hasLogoutControl) add(LoginVerificationEvidence.LOGOUT_BUTTON_PRESENT)
                if (hasBalanceData || balanceText.isNotBlank() || timeLeftText.isNotBlank()) {
                    add(LoginVerificationEvidence.BALANCE_OR_TIME_EXTRACTED)
                }
                if (isKnownSuccessUrl) add(LoginVerificationEvidence.STATUS_URL_REDIRECT)
                if (internetCheckPassed == true) add(LoginVerificationEvidence.REAL_INTERNET_CONFIRMED)
            }

            if (!current.state.canTransitionTo(LoginAttemptState.SUCCESS)) {
                // Must NEVER jump directly from PREPARING / FORM_DETECTED / SUBMITTING -> SUCCESS
                deps.diagnosticStore.recordEvent(
                    event = buildEvent(
                        timestamp = timeProvider(),
                        type = SilentLoginShadowEventType.SHADOW_SKIPPED,
                        attempt = current,
                        portalHostOverride = safeHost.orEmpty(),
                        reason = "success_observed_without_verifying_${current.state.name}"
                    ),
                    secretCardCode = cardCodeToRedact
                )
                return@runCatching
            }

            if (evidences.isNotEmpty()) {
                val completed = deps.manager.completeSuccess(
                    attemptId = current.attemptId,
                    evidences = evidences,
                    balanceText = balanceText.ifBlank { null },
                    timeLeftText = timeLeftText.ifBlank { null },
                    statusDetails = statusDetails.ifBlank { null },
                    portalHost = safeHost,
                    internetCheckPassed = internetCheckPassed
                )
                if (completed) {
                    val updated = deps.manager.currentAttempt.value ?: return@runCatching
                    deps.diagnosticStore.updateSnapshotFromAttempt(updated)
                    deps.diagnosticStore.recordEvent(
                        event = buildEvent(
                            timestamp = updated.finishedAt ?: timeProvider(),
                            type = SilentLoginShadowEventType.SUCCESS_OBSERVED,
                            attempt = updated,
                            finalResult = "SUCCESS"
                        ),
                        secretCardCode = cardCodeToRedact
                    )
                }
            } else {
                // Weak evidence only (e.g. URL changed without DOM status/logout/balance/internet proof).
                // Never invent STATUS_PAGE or REAL_INTERNET_CONFIRMED. Close the shadow attempt safely
                // as UNVERIFIED_AFTER_SUBMIT in manager while logging SUCCESS_OBSERVED_WITH_WEAK_EVIDENCE.
                deps.manager.completeFailure(
                    attemptId = current.attemptId,
                    reason = LoginFailureReason.UNVERIFIED_AFTER_SUBMIT,
                    rawPortalMessage = "weak_success_signal_only",
                    userMessage = "تم رصد نجاح في المسار الإنتاجي بإشارة ضعيفة فقط دون دليل تحقق مؤكد",
                    internetCheckPassed = internetCheckPassed
                )
                val updated = deps.manager.currentAttempt.value ?: current
                val weakEvidenceList = listOf("WEAK_SIGNAL_ONLY")
                deps.diagnosticStore.updateSnapshotFromAttempt(
                    attempt = updated,
                    finalResultOverride = "SUCCESS_WITH_WEAK_EVIDENCE",
                    isWeakEvidenceSuccess = true,
                    evidencesOverride = weakEvidenceList
                )
                deps.diagnosticStore.recordEvent(
                    event = buildEvent(
                        timestamp = updated.finishedAt ?: timeProvider(),
                        type = SilentLoginShadowEventType.SUCCESS_OBSERVED_WITH_WEAK_EVIDENCE,
                        attempt = updated,
                        portalHostOverride = safeHost.orEmpty(),
                        verificationEvidencesOverride = weakEvidenceList,
                        finalResult = "SUCCESS_WITH_WEAK_EVIDENCE",
                        reason = "weak_evidence_only",
                        isWeakEvidenceSuccess = true
                    ),
                    secretCardCode = cardCodeToRedact
                )
            }
        }.onFailure { error ->
            containError(deps, "onSuccessObserved", error, timeProvider, logger)
        }
    }

    fun onPreviewAttemptSubmitted(
        context: Context?,
        previewAttemptSeq: Long,
        cardCode: String,
        fixedSsid: String = "",
        fixedProviderKey: String = "",
        portalUrlOrHost: String? = null,
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ): ShadowAttemptHandle {
        val deps = resolveDependenciesOrNull(context, timeProvider = timeProvider, logger = logger)
            ?: return ShadowAttemptHandle(
                serviceAttemptSeq = previewAttemptSeq,
                shadowAttemptId = null,
                skippedReason = "unexpected_context"
            )
        return onPreviewAttemptSubmittedWithDeps(
            deps = deps,
            previewAttemptSeq = previewAttemptSeq,
            cardCode = cardCode,
            fixedSsid = fixedSsid,
            fixedProviderKey = fixedProviderKey,
            portalUrlOrHost = portalUrlOrHost,
            timeProvider = timeProvider,
            logger = logger
        )
    }

    fun onPreviewAttemptSubmittedWithDeps(
        deps: ShadowDependencies,
        previewAttemptSeq: Long,
        cardCode: String,
        fixedSsid: String = "",
        fixedProviderKey: String = "",
        portalUrlOrHost: String? = null,
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ): ShadowAttemptHandle {
        val handle = onAttemptStartedWithDeps(
            deps = deps,
            serviceAttemptSeq = previewAttemptSeq,
            cardCode = cardCode,
            fixedSsid = fixedSsid,
            fixedProviderKey = fixedProviderKey,
            portalUrlOrHost = portalUrlOrHost,
            mode = LoginMode.PREVIEW,
            timeProvider = timeProvider,
            logger = logger
        )
        if (handle.shadowAttemptId != null && !handle.rejectedByPolicy) {
            onLoadingPortalWithDeps(deps, handle, previewAttemptSeq, portalUrlOrHost, timeProvider, logger)
            onFormDetectedAndFilledWithDeps(deps, handle, previewAttemptSeq, true, true, portalUrlOrHost, timeProvider, logger)
            onSubmittingWithDeps(deps, handle, previewAttemptSeq, portalUrlOrHost, timeProvider, logger)
        }
        return handle
    }

    fun onAlreadyAuthenticatedObserved(
        context: Context?,
        handle: ShadowAttemptHandle?,
        currentServiceAttemptSeq: Long,
        portalUrlOrHost: String? = null,
        balanceText: String = "",
        timeLeftText: String = "",
        statusDetails: String = "",
        hasStatusPage: Boolean = false,
        hasLogoutControl: Boolean = false,
        hasBalanceData: Boolean = false,
        isValidatedWifiSession: Boolean = false,
        internetCheckPassed: Boolean? = null,
        cardCodeToRedact: String = "",
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ) {
        val deps = resolveDependenciesOrNull(context, logger = logger) ?: return
        onAlreadyAuthenticatedObservedWithDeps(
            deps = deps,
            handle = handle,
            currentServiceAttemptSeq = currentServiceAttemptSeq,
            portalUrlOrHost = portalUrlOrHost,
            balanceText = balanceText,
            timeLeftText = timeLeftText,
            statusDetails = statusDetails,
            hasStatusPage = hasStatusPage,
            hasLogoutControl = hasLogoutControl,
            hasBalanceData = hasBalanceData,
            isValidatedWifiSession = isValidatedWifiSession,
            internetCheckPassed = internetCheckPassed,
            cardCodeToRedact = cardCodeToRedact,
            timeProvider = timeProvider,
            logger = logger
        )
    }

    fun onAlreadyAuthenticatedObservedWithDeps(
        deps: ShadowDependencies,
        handle: ShadowAttemptHandle?,
        currentServiceAttemptSeq: Long,
        portalUrlOrHost: String? = null,
        balanceText: String = "",
        timeLeftText: String = "",
        statusDetails: String = "",
        hasStatusPage: Boolean = false,
        hasLogoutControl: Boolean = false,
        hasBalanceData: Boolean = false,
        isValidatedWifiSession: Boolean = false,
        internetCheckPassed: Boolean? = null,
        cardCodeToRedact: String = "",
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ) {
        runCatching {
            val current = validateBoundAttempt(
                deps = deps,
                handle = handle,
                currentServiceAttemptSeq = currentServiceAttemptSeq,
                stage = "already_authenticated",
                timeProvider = timeProvider
            ) ?: return@runCatching

            val safeHost = SilentLoginShadowDiagnosticStore.sanitizePortalHost(portalUrlOrHost).ifBlank { null }
            val evidences = buildAlreadyAuthenticatedEvidences(
                hasStatusPage = hasStatusPage,
                hasLogoutControl = hasLogoutControl,
                hasBalanceData = hasBalanceData || balanceText.isNotBlank() || timeLeftText.isNotBlank(),
                isValidatedWifiSession = isValidatedWifiSession,
                internetCheckPassed = internetCheckPassed
            )
            if (evidences.isEmpty()) {
                deps.diagnosticStore.recordEvent(
                    event = buildEvent(
                        timestamp = timeProvider(),
                        type = SilentLoginShadowEventType.SHADOW_SKIPPED,
                        attempt = current,
                        portalHostOverride = safeHost.orEmpty(),
                        reason = "already_authenticated_no_evidence"
                    ),
                    secretCardCode = cardCodeToRedact
                )
                return@runCatching
            }

            if (!current.state.canTransitionTo(LoginAttemptState.ALREADY_AUTHENTICATED)) {
                deps.diagnosticStore.recordEvent(
                    event = buildEvent(
                        timestamp = timeProvider(),
                        type = SilentLoginShadowEventType.SHADOW_SKIPPED,
                        attempt = current,
                        portalHostOverride = safeHost.orEmpty(),
                        reason = "already_authenticated_disallowed_from_${current.state.name}"
                    ),
                    secretCardCode = cardCodeToRedact
                )
                return@runCatching
            }

            val completed = deps.manager.completeAlreadyAuthenticated(
                attemptId = current.attemptId,
                evidences = evidences,
                balanceText = balanceText.ifBlank { null },
                timeLeftText = timeLeftText.ifBlank { null },
                statusDetails = statusDetails.ifBlank { null },
                portalHost = safeHost,
                internetCheckPassed = internetCheckPassed
            )
            if (completed) {
                val updated = deps.manager.currentAttempt.value ?: return@runCatching
                deps.diagnosticStore.updateSnapshotFromAttempt(updated)
                val ts = updated.finishedAt ?: timeProvider()
                deps.diagnosticStore.recordEvent(
                    event = buildEvent(
                        timestamp = ts,
                        type = SilentLoginShadowEventType.ALREADY_AUTHENTICATED_DETECTED,
                        attempt = updated,
                        finalResult = "ALREADY_AUTHENTICATED",
                        reason = LoginAttemptManager.ALREADY_AUTHENTICATED_REASON_AR
                    ),
                    secretCardCode = cardCodeToRedact
                )
                if (updated.maskedCardCode.isNotBlank() || cardCodeToRedact.isNotBlank()) {
                    deps.diagnosticStore.recordEvent(
                        event = buildEvent(
                            timestamp = ts,
                            type = SilentLoginShadowEventType.CARD_NOT_SUBMITTED,
                            attempt = updated,
                            finalResult = "ALREADY_AUTHENTICATED",
                            reason = LoginAttemptManager.ALREADY_AUTHENTICATED_REASON_AR
                        ),
                        secretCardCode = cardCodeToRedact
                    )
                }
                deps.diagnosticStore.recordEvent(
                    event = buildEvent(
                        timestamp = ts,
                        type = SilentLoginShadowEventType.LAST_CARD_SAVE_SKIPPED_ALREADY_AUTHENTICATED_NO_SUBMIT,
                        attempt = updated,
                        finalResult = "ALREADY_AUTHENTICATED",
                        reason = "already_authenticated_without_submit"
                    ),
                    secretCardCode = cardCodeToRedact
                )
                logger(
                    "already_authenticated id=${SilentLoginShadowDiagnosticStore.shortenId(updated.attemptId)} " +
                        "provider=${updated.providerKey} saveLast=false"
                )
            }
        }.onFailure { error ->
            containError(deps, "onAlreadyAuthenticatedObserved", error, timeProvider, logger)
        }
    }

    fun onPreviewAlreadyAuthenticatedObserved(
        context: Context?,
        fixedSsid: String = "",
        fixedProviderKey: String = "",
        portalUrlOrHost: String? = null,
        balanceText: String = "",
        timeLeftText: String = "",
        statusDetails: String = "",
        hasStatusPage: Boolean = false,
        hasLogoutControl: Boolean = false,
        hasBalanceData: Boolean = false,
        isValidatedWifiSession: Boolean = false,
        internetCheckPassed: Boolean? = null,
        unsubmittedCardCode: String = "",
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ): String? {
        val deps = resolveDependenciesOrNull(context, logger = logger) ?: return null
        return onPreviewAlreadyAuthenticatedObservedWithDeps(
            deps = deps,
            fixedSsid = fixedSsid,
            fixedProviderKey = fixedProviderKey,
            portalUrlOrHost = portalUrlOrHost,
            balanceText = balanceText,
            timeLeftText = timeLeftText,
            statusDetails = statusDetails,
            hasStatusPage = hasStatusPage,
            hasLogoutControl = hasLogoutControl,
            hasBalanceData = hasBalanceData,
            isValidatedWifiSession = isValidatedWifiSession,
            internetCheckPassed = internetCheckPassed,
            unsubmittedCardCode = unsubmittedCardCode,
            timeProvider = timeProvider,
            logger = logger
        )
    }

    fun onPreviewAlreadyAuthenticatedObservedWithDeps(
        deps: ShadowDependencies,
        fixedSsid: String = "",
        fixedProviderKey: String = "",
        portalUrlOrHost: String? = null,
        balanceText: String = "",
        timeLeftText: String = "",
        statusDetails: String = "",
        hasStatusPage: Boolean = false,
        hasLogoutControl: Boolean = false,
        hasBalanceData: Boolean = false,
        isValidatedWifiSession: Boolean = false,
        internetCheckPassed: Boolean? = null,
        unsubmittedCardCode: String = "",
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ): String? {
        return runCatching {
            val evidences = buildAlreadyAuthenticatedEvidences(
                hasStatusPage = hasStatusPage,
                hasLogoutControl = hasLogoutControl,
                hasBalanceData = hasBalanceData || balanceText.isNotBlank() || timeLeftText.isNotBlank(),
                isValidatedWifiSession = isValidatedWifiSession,
                internetCheckPassed = internetCheckPassed
            )
            if (evidences.isEmpty()) return@runCatching null

            val session = resolveSessionForAttemptStart(
                repositorySession = deps.sessionRepository.currentSession.value,
                fixedSsid = fixedSsid,
                fixedProviderKey = fixedProviderKey,
                portalUrlOrHost = portalUrlOrHost
            )
            val safeHost = SilentLoginShadowDiagnosticStore.sanitizePortalHost(portalUrlOrHost)
                .ifBlank { SilentLoginShadowDiagnosticStore.sanitizePortalHost(session.gatewayHost) }
                .ifBlank { null }

            when (
                val result = deps.manager.recordAlreadyAuthenticatedSession(
                    session = session,
                    mode = LoginMode.PREVIEW,
                    evidences = evidences,
                    cardCode = unsubmittedCardCode.trim().takeIf { it.isNotEmpty() },
                    portalHost = safeHost,
                    balanceText = balanceText.ifBlank { null },
                    timeLeftText = timeLeftText.ifBlank { null },
                    statusDetails = statusDetails.ifBlank { null },
                    internetCheckPassed = internetCheckPassed,
                    policy = ActiveAttemptPolicy.REJECT_NEW
                )
            ) {
                is StartAttemptResult.Started -> {
                    val recorded = result.attempt
                    deps.diagnosticStore.updateSnapshotFromAttempt(recorded)
                    val ts = recorded.finishedAt ?: timeProvider()
                    deps.diagnosticStore.recordEvent(
                        event = buildEvent(
                            timestamp = ts,
                            type = SilentLoginShadowEventType.ALREADY_AUTHENTICATED_DETECTED,
                            attempt = recorded,
                            finalResult = "ALREADY_AUTHENTICATED",
                            reason = LoginAttemptManager.ALREADY_AUTHENTICATED_REASON_AR
                        ),
                        secretCardCode = unsubmittedCardCode
                    )
                    if (unsubmittedCardCode.isNotBlank()) {
                        deps.diagnosticStore.recordEvent(
                            event = buildEvent(
                                timestamp = ts,
                                type = SilentLoginShadowEventType.CARD_NOT_SUBMITTED,
                                attempt = recorded,
                                finalResult = "ALREADY_AUTHENTICATED",
                                reason = LoginAttemptManager.ALREADY_AUTHENTICATED_REASON_AR
                            ),
                            secretCardCode = unsubmittedCardCode
                        )
                    }
                    deps.diagnosticStore.recordEvent(
                        event = buildEvent(
                            timestamp = ts,
                            type = SilentLoginShadowEventType.LAST_CARD_SAVE_SKIPPED_ALREADY_AUTHENTICATED_NO_SUBMIT,
                            attempt = recorded,
                            finalResult = "ALREADY_AUTHENTICATED",
                            reason = "already_authenticated_without_submit"
                        ),
                        secretCardCode = unsubmittedCardCode
                    )
                    logger(
                        "preview_already_authenticated id=${SilentLoginShadowDiagnosticStore.shortenId(recorded.attemptId)} " +
                            "provider=${recorded.providerKey} saveLast=false"
                    )
                    recorded.attemptId
                }

                is StartAttemptResult.Rejected -> {
                    deps.diagnosticStore.recordEvent(
                        event = SilentLoginShadowEvent(
                            timestamp = timeProvider(),
                            eventType = SilentLoginShadowEventType.START_REJECTED_ACTIVE_ATTEMPT,
                            shortAttemptId = SilentLoginShadowDiagnosticStore.shortenId(result.activeAttemptId),
                            shortSessionId = SilentLoginShadowDiagnosticStore.shortenId(session.sessionId),
                            ssid = session.ssid,
                            providerKey = session.providerKey,
                            loginMode = LoginMode.PREVIEW.name,
                            state = deps.manager.currentAttempt.value?.state?.name ?: LoginAttemptState.IDLE.name,
                            portalHost = safeHost.orEmpty(),
                            maskedCardCode = if (unsubmittedCardCode.isNotBlank()) {
                                CardCodeRedactor.mask(unsubmittedCardCode)
                            } else {
                                ""
                            },
                            reason = result.reason.name,
                            alreadyAuthenticated = true,
                            shouldSaveLastCard = false
                        ),
                        secretCardCode = unsubmittedCardCode
                    )
                    null
                }
            }
        }.getOrElse { error ->
            containError(deps, "onPreviewAlreadyAuthenticatedObserved", error, timeProvider, logger)
            null
        }
    }

    private fun buildAlreadyAuthenticatedEvidences(
        hasStatusPage: Boolean,
        hasLogoutControl: Boolean,
        hasBalanceData: Boolean,
        isValidatedWifiSession: Boolean = false,
        internetCheckPassed: Boolean?
    ): Set<LoginVerificationEvidence> = buildSet {
        if (hasStatusPage) add(LoginVerificationEvidence.ALREADY_AUTHENTICATED_STATUS_PAGE)
        if (hasLogoutControl) add(LoginVerificationEvidence.ALREADY_AUTHENTICATED_LOGOUT_CONTROL)
        if (hasBalanceData) add(LoginVerificationEvidence.ALREADY_AUTHENTICATED_BALANCE_FOUND)
        if (isValidatedWifiSession) add(LoginVerificationEvidence.ALREADY_AUTHENTICATED_NETWORK_VALIDATED)
        if (internetCheckPassed == true && isNotEmpty()) {
            add(LoginVerificationEvidence.ALREADY_AUTHENTICATED_INTERNET_ACCESS)
        }
    }

    fun onFailureObserved(
        context: Context?,
        handle: ShadowAttemptHandle?,
        currentServiceAttemptSeq: Long,
        explicitReason: LoginFailureReason = LoginFailureReason.UNKNOWN,
        rawPortalMessage: String? = null,
        portalUrlOrHost: String? = null,
        internetCheckPassed: Boolean? = null,
        cardCodeToRedact: String = "",
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ) {
        val deps = resolveDependenciesOrNull(context, logger = logger) ?: return
        onFailureObservedWithDeps(
            deps = deps,
            handle = handle,
            currentServiceAttemptSeq = currentServiceAttemptSeq,
            explicitReason = explicitReason,
            rawPortalMessage = rawPortalMessage,
            portalUrlOrHost = portalUrlOrHost,
            internetCheckPassed = internetCheckPassed,
            cardCodeToRedact = cardCodeToRedact,
            timeProvider = timeProvider,
            logger = logger
        )
    }

    fun onFailureObservedWithDeps(
        deps: ShadowDependencies,
        handle: ShadowAttemptHandle?,
        currentServiceAttemptSeq: Long,
        explicitReason: LoginFailureReason = LoginFailureReason.UNKNOWN,
        rawPortalMessage: String? = null,
        portalUrlOrHost: String? = null,
        internetCheckPassed: Boolean? = null,
        cardCodeToRedact: String = "",
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ) {
        runCatching {
            val current = validateBoundAttempt(
                deps = deps,
                handle = handle,
                currentServiceAttemptSeq = currentServiceAttemptSeq,
                stage = "failure",
                timeProvider = timeProvider
            ) ?: return@runCatching

            val sensitiveToRedact = cardCodeToRedact.trim()
                .takeIf { it.isNotEmpty() }
                ?.let { runCatching { SensitiveCardCode.from(it) }.getOrNull() }
                ?: current.cardCode

            val classified = PortalErrorClassifier.classifyFailure(
                explicitReason = explicitReason,
                rawPortalMessage = rawPortalMessage,
                cardCodeToRedact = sensitiveToRedact
            )

            val completed = deps.manager.completeFailure(
                attemptId = current.attemptId,
                reason = classified.reason,
                rawPortalMessage = rawPortalMessage,
                userMessage = classified.userMessage,
                internetCheckPassed = internetCheckPassed
            )
            if (completed) {
                val updated = deps.manager.currentAttempt.value ?: return@runCatching
                val effectiveHost = SilentLoginShadowDiagnosticStore.sanitizePortalHost(portalUrlOrHost)
                    .ifBlank { updated.portalHost.orEmpty() }
                deps.diagnosticStore.updateSnapshotFromAttempt(updated)
                deps.diagnosticStore.recordEvent(
                    event = buildEvent(
                        timestamp = updated.finishedAt ?: timeProvider(),
                        type = SilentLoginShadowEventType.FAILURE_OBSERVED,
                        attempt = updated,
                        portalHostOverride = effectiveHost,
                        finalResult = "FAILURE",
                        reason = classified.sanitizedRawMessage.takeIf { it.isNotBlank() }
                    ),
                    secretCardCode = cardCodeToRedact
                )
            }
        }.onFailure { error ->
            containError(deps, "onFailureObserved", error, timeProvider, logger)
        }
    }

    fun onNeedsUserActionObserved(
        context: Context?,
        handle: ShadowAttemptHandle?,
        currentServiceAttemptSeq: Long,
        reason: LoginFailureReason = LoginFailureReason.UNKNOWN,
        userMessage: String? = null,
        portalUrlOrHost: String? = null,
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ) {
        val deps = resolveDependenciesOrNull(context, logger = logger) ?: return
        onNeedsUserActionObservedWithDeps(
            deps = deps,
            handle = handle,
            currentServiceAttemptSeq = currentServiceAttemptSeq,
            reason = reason,
            userMessage = userMessage,
            portalUrlOrHost = portalUrlOrHost,
            timeProvider = timeProvider,
            logger = logger
        )
    }

    fun onNeedsUserActionObservedWithDeps(
        deps: ShadowDependencies,
        handle: ShadowAttemptHandle?,
        currentServiceAttemptSeq: Long,
        reason: LoginFailureReason = LoginFailureReason.UNKNOWN,
        userMessage: String? = null,
        portalUrlOrHost: String? = null,
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ) {
        runCatching {
            val current = validateBoundAttempt(
                deps = deps,
                handle = handle,
                currentServiceAttemptSeq = currentServiceAttemptSeq,
                stage = "needs_user_action",
                timeProvider = timeProvider
            ) ?: return@runCatching

            val transitioned = deps.manager.markNeedsUserAction(
                attemptId = current.attemptId,
                reason = reason,
                userMessage = userMessage
            )
            if (transitioned) {
                val updated = deps.manager.currentAttempt.value ?: return@runCatching
                val effectiveHost = SilentLoginShadowDiagnosticStore.sanitizePortalHost(portalUrlOrHost)
                    .ifBlank { updated.portalHost.orEmpty() }
                deps.diagnosticStore.updateSnapshotFromAttempt(updated)
                deps.diagnosticStore.recordEvent(
                    buildEvent(
                        timestamp = timeProvider(),
                        type = SilentLoginShadowEventType.NEEDS_USER_ACTION_OBSERVED,
                        attempt = updated,
                        portalHostOverride = effectiveHost,
                        reason = userMessage
                    )
                )
            }
        }.onFailure { error ->
            containError(deps, "onNeedsUserActionObserved", error, timeProvider, logger)
        }
    }

    fun commitOfficialSuccess(
        context: Context?,
        handle: ShadowAttemptHandle?,
        currentServiceAttemptSeq: Long,
        portalUrlOrHost: String? = null,
        balanceText: String = "",
        timeLeftText: String = "",
        statusDetails: String = "",
        hasStatusPageDom: Boolean = false,
        hasLogoutControl: Boolean = false,
        hasBalanceData: Boolean = false,
        isKnownSuccessUrl: Boolean = false,
        internetCheckPassed: Boolean? = null,
        cardCodeToRedact: String = "",
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ): OfficialOutcomeTransition {
        val deps = resolveDependenciesOrNull(context, logger = logger)
            ?: return OfficialOutcomeTransition(accepted = false)
        return commitOfficialSuccessWithDeps(
            deps = deps,
            handle = handle,
            currentServiceAttemptSeq = currentServiceAttemptSeq,
            portalUrlOrHost = portalUrlOrHost,
            balanceText = balanceText,
            timeLeftText = timeLeftText,
            statusDetails = statusDetails,
            hasStatusPageDom = hasStatusPageDom,
            hasLogoutControl = hasLogoutControl,
            hasBalanceData = hasBalanceData,
            isKnownSuccessUrl = isKnownSuccessUrl,
            internetCheckPassed = internetCheckPassed,
            cardCodeToRedact = cardCodeToRedact,
            timeProvider = timeProvider,
            logger = logger
        )
    }

    fun commitOfficialSuccessWithDeps(
        deps: ShadowDependencies,
        handle: ShadowAttemptHandle?,
        currentServiceAttemptSeq: Long,
        portalUrlOrHost: String? = null,
        balanceText: String = "",
        timeLeftText: String = "",
        statusDetails: String = "",
        hasStatusPageDom: Boolean = false,
        hasLogoutControl: Boolean = false,
        hasBalanceData: Boolean = false,
        isKnownSuccessUrl: Boolean = false,
        internetCheckPassed: Boolean? = null,
        cardCodeToRedact: String = "",
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ): OfficialOutcomeTransition {
        return runCatching {
            val current = validateBoundAttempt(
                deps = deps,
                handle = handle,
                currentServiceAttemptSeq = currentServiceAttemptSeq,
                stage = "official_success",
                timeProvider = timeProvider
            ) ?: return@runCatching OfficialOutcomeTransition(
                accepted = false,
                rejectedAsDuplicateOrStale = true
            )

            val safeHost = SilentLoginShadowDiagnosticStore.sanitizePortalHost(portalUrlOrHost).ifBlank { null }
            val strongEvidences = buildSet {
                if (hasStatusPageDom) add(LoginVerificationEvidence.STATUS_PAGE_DOM)
                if (hasLogoutControl) add(LoginVerificationEvidence.LOGOUT_BUTTON_PRESENT)
                if (hasBalanceData || balanceText.isNotBlank() || timeLeftText.isNotBlank()) {
                    add(LoginVerificationEvidence.BALANCE_OR_TIME_EXTRACTED)
                }
                if (internetCheckPassed == true) add(LoginVerificationEvidence.REAL_INTERNET_CONFIRMED)
            }
            val evidences = buildSet {
                addAll(strongEvidences)
                if (strongEvidences.isNotEmpty() && isKnownSuccessUrl) {
                    add(LoginVerificationEvidence.STATUS_URL_REDIRECT)
                }
                if (strongEvidences.size >= 2) {
                    add(LoginVerificationEvidence.COMBINED_SIGNALS)
                }
            }

            if (!current.state.canTransitionTo(LoginAttemptState.SUCCESS)) {
                deps.diagnosticStore.recordEvent(
                    event = buildEvent(
                        timestamp = timeProvider(),
                        type = SilentLoginShadowEventType.SHADOW_SKIPPED,
                        attempt = current,
                        portalHostOverride = safeHost.orEmpty(),
                        reason = "official_success_without_verifying_${current.state.name}"
                    ),
                    secretCardCode = cardCodeToRedact
                )
                return@runCatching OfficialOutcomeTransition(accepted = false)
            }

            if (strongEvidences.isEmpty()) {
                // Weak evidence only (e.g. URL shift / host only) MUST NEVER produce LoginResult.Success in 1.1.0.
                val failed = deps.manager.completeFailureResult(
                    attemptId = current.attemptId,
                    reason = LoginFailureReason.UNVERIFIED_AFTER_SUBMIT,
                    rawPortalMessage = "weak_success_signal_only",
                    userMessage = "تعذر تأكيد نجاح الدخول",
                    internetCheckPassed = internetCheckPassed
                ) ?: run {
                    deps.diagnosticStore.recordDuplicateTerminalCallbackIgnored(current.attemptId)
                    return@runCatching OfficialOutcomeTransition(
                        accepted = false,
                        rejectedAsDuplicateOrStale = true
                    )
                }
                val weakEvidenceList = listOf("WEAK_SIGNAL_ONLY")
                deps.diagnosticStore.updateSnapshotFromAttempt(
                    attempt = failed,
                    finalResultOverride = "FAILURE",
                    isWeakEvidenceSuccess = true,
                    evidencesOverride = weakEvidenceList,
                    saveLastCardResultOverride = "SKIPPED"
                )
                deps.diagnosticStore.recordEvent(
                    event = buildEvent(
                        timestamp = failed.finishedAt ?: timeProvider(),
                        type = SilentLoginShadowEventType.SUCCESS_OBSERVED_WITH_WEAK_EVIDENCE,
                        attempt = failed,
                        portalHostOverride = safeHost.orEmpty(),
                        verificationEvidencesOverride = weakEvidenceList,
                        finalResult = "FAILURE",
                        reason = "weak_evidence_rejected_as_unverified",
                        isWeakEvidenceSuccess = true
                    ),
                    secretCardCode = cardCodeToRedact
                )
                deps.diagnosticStore.recordEvent(
                    event = buildEvent(
                        timestamp = failed.finishedAt ?: timeProvider(),
                        type = SilentLoginShadowEventType.FAILURE_OBSERVED,
                        attempt = failed,
                        portalHostOverride = safeHost.orEmpty(),
                        finalResult = "FAILURE",
                        reason = "weak_evidence_rejected_as_unverified"
                    ),
                    secretCardCode = cardCodeToRedact
                )
                return@runCatching OfficialOutcomeTransition(
                    accepted = true,
                    attempt = failed,
                    result = failed.result
                )
            }

            val completed = deps.manager.completeSuccessResult(
                attemptId = current.attemptId,
                evidences = evidences,
                balanceText = balanceText.ifBlank { null },
                timeLeftText = timeLeftText.ifBlank { null },
                statusDetails = statusDetails.ifBlank { null },
                portalHost = safeHost,
                internetCheckPassed = internetCheckPassed
            ) ?: run {
                deps.diagnosticStore.recordDuplicateTerminalCallbackIgnored(current.attemptId)
                return@runCatching OfficialOutcomeTransition(
                    accepted = false,
                    rejectedAsDuplicateOrStale = true
                )
            }

            deps.diagnosticStore.updateSnapshotFromAttempt(completed)
            deps.diagnosticStore.recordEvent(
                event = buildEvent(
                    timestamp = completed.finishedAt ?: timeProvider(),
                    type = SilentLoginShadowEventType.SUCCESS_OBSERVED,
                    attempt = completed,
                    finalResult = "SUCCESS"
                ),
                secretCardCode = cardCodeToRedact
            )
            OfficialOutcomeTransition(
                accepted = true,
                attempt = completed,
                result = completed.result
            )
        }.getOrElse { error ->
            containError(deps, "commitOfficialSuccess", error, timeProvider, logger)
            OfficialOutcomeTransition(accepted = false)
        }
    }

    fun commitOfficialAlreadyAuthenticated(
        context: Context?,
        handle: ShadowAttemptHandle?,
        currentServiceAttemptSeq: Long,
        portalUrlOrHost: String? = null,
        balanceText: String = "",
        timeLeftText: String = "",
        statusDetails: String = "",
        hasStatusPage: Boolean = false,
        hasLogoutControl: Boolean = false,
        hasBalanceData: Boolean = false,
        isValidatedWifiSession: Boolean = false,
        internetCheckPassed: Boolean? = null,
        cardCodeToRedact: String = "",
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ): OfficialOutcomeTransition {
        val deps = resolveDependenciesOrNull(context, logger = logger)
            ?: return OfficialOutcomeTransition(accepted = false)
        return commitOfficialAlreadyAuthenticatedWithDeps(
            deps = deps,
            handle = handle,
            currentServiceAttemptSeq = currentServiceAttemptSeq,
            portalUrlOrHost = portalUrlOrHost,
            balanceText = balanceText,
            timeLeftText = timeLeftText,
            statusDetails = statusDetails,
            hasStatusPage = hasStatusPage,
            hasLogoutControl = hasLogoutControl,
            hasBalanceData = hasBalanceData,
            isValidatedWifiSession = isValidatedWifiSession,
            internetCheckPassed = internetCheckPassed,
            cardCodeToRedact = cardCodeToRedact,
            timeProvider = timeProvider,
            logger = logger
        )
    }

    fun commitOfficialAlreadyAuthenticatedWithDeps(
        deps: ShadowDependencies,
        handle: ShadowAttemptHandle?,
        currentServiceAttemptSeq: Long,
        portalUrlOrHost: String? = null,
        balanceText: String = "",
        timeLeftText: String = "",
        statusDetails: String = "",
        hasStatusPage: Boolean = false,
        hasLogoutControl: Boolean = false,
        hasBalanceData: Boolean = false,
        isValidatedWifiSession: Boolean = false,
        internetCheckPassed: Boolean? = null,
        cardCodeToRedact: String = "",
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ): OfficialOutcomeTransition {
        return runCatching {
            val current = validateBoundAttempt(
                deps = deps,
                handle = handle,
                currentServiceAttemptSeq = currentServiceAttemptSeq,
                stage = "official_already_authenticated",
                timeProvider = timeProvider
            ) ?: return@runCatching OfficialOutcomeTransition(
                accepted = false,
                rejectedAsDuplicateOrStale = true
            )

            val safeHost = SilentLoginShadowDiagnosticStore.sanitizePortalHost(portalUrlOrHost).ifBlank { null }
            val evidences = buildAlreadyAuthenticatedEvidences(
                hasStatusPage = hasStatusPage,
                hasLogoutControl = hasLogoutControl,
                hasBalanceData = hasBalanceData || balanceText.isNotBlank() || timeLeftText.isNotBlank(),
                isValidatedWifiSession = isValidatedWifiSession,
                internetCheckPassed = internetCheckPassed
            )
            if (evidences.isEmpty()) {
                deps.diagnosticStore.recordEvent(
                    event = buildEvent(
                        timestamp = timeProvider(),
                        type = SilentLoginShadowEventType.SHADOW_SKIPPED,
                        attempt = current,
                        portalHostOverride = safeHost.orEmpty(),
                        reason = "already_authenticated_no_evidence"
                    ),
                    secretCardCode = cardCodeToRedact
                )
                return@runCatching OfficialOutcomeTransition(accepted = false)
            }

            if (!current.state.canTransitionTo(LoginAttemptState.ALREADY_AUTHENTICATED)) {
                deps.diagnosticStore.recordEvent(
                    event = buildEvent(
                        timestamp = timeProvider(),
                        type = SilentLoginShadowEventType.SHADOW_SKIPPED,
                        attempt = current,
                        portalHostOverride = safeHost.orEmpty(),
                        reason = "already_authenticated_disallowed_from_${current.state.name}"
                    ),
                    secretCardCode = cardCodeToRedact
                )
                return@runCatching OfficialOutcomeTransition(accepted = false)
            }

            val completed = deps.manager.completeAlreadyAuthenticatedResult(
                attemptId = current.attemptId,
                evidences = evidences,
                balanceText = balanceText.ifBlank { null },
                timeLeftText = timeLeftText.ifBlank { null },
                statusDetails = statusDetails.ifBlank { null },
                portalHost = safeHost,
                internetCheckPassed = internetCheckPassed
            ) ?: run {
                deps.diagnosticStore.recordDuplicateTerminalCallbackIgnored(current.attemptId)
                return@runCatching OfficialOutcomeTransition(
                    accepted = false,
                    rejectedAsDuplicateOrStale = true
                )
            }

            deps.diagnosticStore.updateSnapshotFromAttempt(
                attempt = completed,
                saveLastCardResultOverride = "SKIPPED"
            )
            val ts = completed.finishedAt ?: timeProvider()
            deps.diagnosticStore.recordEvent(
                event = buildEvent(
                    timestamp = ts,
                    type = SilentLoginShadowEventType.ALREADY_AUTHENTICATED_DETECTED,
                    attempt = completed,
                    finalResult = "ALREADY_AUTHENTICATED",
                    reason = LoginAttemptManager.ALREADY_AUTHENTICATED_REASON_AR
                ),
                secretCardCode = cardCodeToRedact
            )
            if (completed.maskedCardCode.isNotBlank() || cardCodeToRedact.isNotBlank()) {
                deps.diagnosticStore.recordEvent(
                    event = buildEvent(
                        timestamp = ts,
                        type = SilentLoginShadowEventType.CARD_NOT_SUBMITTED,
                        attempt = completed,
                        finalResult = "ALREADY_AUTHENTICATED",
                        reason = LoginAttemptManager.ALREADY_AUTHENTICATED_REASON_AR
                    ),
                    secretCardCode = cardCodeToRedact
                )
            }
            deps.diagnosticStore.recordEvent(
                event = buildEvent(
                    timestamp = ts,
                    type = SilentLoginShadowEventType.LAST_CARD_SAVE_SKIPPED_ALREADY_AUTHENTICATED_NO_SUBMIT,
                    attempt = completed,
                    finalResult = "ALREADY_AUTHENTICATED",
                    reason = "already_authenticated_without_submit"
                ),
                secretCardCode = cardCodeToRedact
            )
            OfficialOutcomeTransition(
                accepted = true,
                attempt = completed,
                result = completed.result
            )
        }.getOrElse { error ->
            containError(deps, "commitOfficialAlreadyAuthenticated", error, timeProvider, logger)
            OfficialOutcomeTransition(accepted = false)
        }
    }

    fun commitOfficialFailure(
        context: Context?,
        handle: ShadowAttemptHandle?,
        currentServiceAttemptSeq: Long,
        explicitReason: LoginFailureReason = LoginFailureReason.UNKNOWN,
        rawPortalMessage: String? = null,
        userMessageOverride: String? = null,
        portalUrlOrHost: String? = null,
        internetCheckPassed: Boolean? = null,
        cardCodeToRedact: String = "",
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ): OfficialOutcomeTransition {
        val deps = resolveDependenciesOrNull(context, logger = logger)
            ?: return OfficialOutcomeTransition(accepted = false)
        return commitOfficialFailureWithDeps(
            deps = deps,
            handle = handle,
            currentServiceAttemptSeq = currentServiceAttemptSeq,
            explicitReason = explicitReason,
            rawPortalMessage = rawPortalMessage,
            userMessageOverride = userMessageOverride,
            portalUrlOrHost = portalUrlOrHost,
            internetCheckPassed = internetCheckPassed,
            cardCodeToRedact = cardCodeToRedact,
            timeProvider = timeProvider,
            logger = logger
        )
    }

    fun commitOfficialFailureWithDeps(
        deps: ShadowDependencies,
        handle: ShadowAttemptHandle?,
        currentServiceAttemptSeq: Long,
        explicitReason: LoginFailureReason = LoginFailureReason.UNKNOWN,
        rawPortalMessage: String? = null,
        userMessageOverride: String? = null,
        portalUrlOrHost: String? = null,
        internetCheckPassed: Boolean? = null,
        cardCodeToRedact: String = "",
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ): OfficialOutcomeTransition {
        return runCatching {
            val current = validateBoundAttempt(
                deps = deps,
                handle = handle,
                currentServiceAttemptSeq = currentServiceAttemptSeq,
                stage = "official_failure",
                timeProvider = timeProvider
            ) ?: return@runCatching OfficialOutcomeTransition(
                accepted = false,
                rejectedAsDuplicateOrStale = true
            )

            val sensitiveToRedact = cardCodeToRedact.trim()
                .takeIf { it.isNotEmpty() }
                ?.let { runCatching { SensitiveCardCode.from(it) }.getOrNull() }
                ?: current.cardCode

            val classified = PortalErrorClassifier.classifyFailure(
                explicitReason = explicitReason,
                rawPortalMessage = rawPortalMessage,
                cardCodeToRedact = sensitiveToRedact
            )

            val completed = deps.manager.completeFailureResult(
                attemptId = current.attemptId,
                reason = classified.reason,
                rawPortalMessage = rawPortalMessage,
                userMessage = userMessageOverride ?: classified.userMessage,
                internetCheckPassed = internetCheckPassed
            ) ?: run {
                deps.diagnosticStore.recordDuplicateTerminalCallbackIgnored(current.attemptId)
                return@runCatching OfficialOutcomeTransition(
                    accepted = false,
                    rejectedAsDuplicateOrStale = true
                )
            }

            val effectiveHost = SilentLoginShadowDiagnosticStore.sanitizePortalHost(portalUrlOrHost)
                .ifBlank { completed.portalHost.orEmpty() }
            deps.diagnosticStore.updateSnapshotFromAttempt(
                attempt = completed,
                saveLastCardResultOverride = "SKIPPED"
            )
            deps.diagnosticStore.recordEvent(
                event = buildEvent(
                    timestamp = completed.finishedAt ?: timeProvider(),
                    type = SilentLoginShadowEventType.FAILURE_OBSERVED,
                    attempt = completed,
                    portalHostOverride = effectiveHost,
                    finalResult = "FAILURE",
                    reason = classified.sanitizedRawMessage.takeIf { it.isNotBlank() }
                ),
                secretCardCode = cardCodeToRedact
            )
            OfficialOutcomeTransition(
                accepted = true,
                attempt = completed,
                result = completed.result
            )
        }.getOrElse { error ->
            containError(deps, "commitOfficialFailure", error, timeProvider, logger)
            OfficialOutcomeTransition(accepted = false)
        }
    }

    fun onLastCardSaveOutcome(
        context: Context?,
        attemptId: String,
        outcomeStatus: String,
        reason: String? = null,
        portalUrlOrHost: String? = null,
        cardCodeToRedact: String = "",
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ) {
        val deps = resolveDependenciesOrNull(context, logger = logger) ?: return
        runCatching {
            deps.diagnosticStore.recordLastCardSaveResult(attemptId, outcomeStatus)
            if (outcomeStatus.equals("FAILED", ignoreCase = true)) {
                val current = deps.manager.currentAttempt.value
                val safeHost = SilentLoginShadowDiagnosticStore.sanitizePortalHost(portalUrlOrHost)
                    .ifBlank { current?.portalHost.orEmpty() }
                if (current != null) {
                    deps.diagnosticStore.recordEvent(
                        event = buildEvent(
                            timestamp = timeProvider(),
                            type = SilentLoginShadowEventType.LAST_CARD_SAVE_FAILED,
                            attempt = current,
                            portalHostOverride = safeHost,
                            finalResult = "SUCCESS",
                            reason = reason ?: "last_card_save_failed"
                        ),
                        secretCardCode = cardCodeToRedact
                    )
                }
            }
        }.onFailure { error ->
            containError(deps, "onLastCardSaveOutcome", error, timeProvider, logger)
        }
    }

    fun onSideEffectsExecuted(
        context: Context?,
        attemptId: String,
        logger: (String) -> Unit = ::debugLog
    ) {
        val deps = resolveDependenciesOrNull(context, logger = logger) ?: return
        runCatching {
            deps.diagnosticStore.recordSideEffectsExecuted(attemptId)
        }
    }

    fun onCancelledObserved(
        context: Context?,
        handle: ShadowAttemptHandle?,
        currentServiceAttemptSeq: Long,
        cancelReason: String = "service_destroyed",
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ) {
        val deps = resolveDependenciesOrNull(context, logger = logger) ?: return
        onCancelledObservedWithDeps(
            deps = deps,
            handle = handle,
            currentServiceAttemptSeq = currentServiceAttemptSeq,
            cancelReason = cancelReason,
            timeProvider = timeProvider,
            logger = logger
        )
    }

    fun onCancelledObservedWithDeps(
        deps: ShadowDependencies,
        handle: ShadowAttemptHandle?,
        currentServiceAttemptSeq: Long,
        cancelReason: String = "service_destroyed",
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ) {
        runCatching {
            val current = validateBoundAttempt(
                deps = deps,
                handle = handle,
                currentServiceAttemptSeq = currentServiceAttemptSeq,
                stage = "cancel:$cancelReason",
                timeProvider = timeProvider
            ) ?: return@runCatching

            val cancelled = deps.manager.cancelAttempt(current.attemptId)
            if (cancelled) {
                val updated = deps.manager.currentAttempt.value ?: return@runCatching
                deps.diagnosticStore.updateSnapshotFromAttempt(
                    attempt = updated,
                    saveLastCardResultOverride = "SKIPPED"
                )
                deps.diagnosticStore.recordEvent(
                    buildEvent(
                        timestamp = updated.finishedAt ?: timeProvider(),
                        type = SilentLoginShadowEventType.CANCELLED_OBSERVED,
                        attempt = updated,
                        finalResult = "CANCELLED",
                        reason = cancelReason
                    )
                )
            }
        }.onFailure { error ->
            containError(deps, "onCancelledObserved", error, timeProvider, logger)
        }
    }

    fun onStaleCallbackObserved(
        context: Context?,
        handle: ShadowAttemptHandle?,
        stage: String,
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ) {
        val deps = resolveDependenciesOrNull(context, logger = logger) ?: return
        onStaleCallbackObservedWithDeps(deps, handle, stage, timeProvider, logger)
    }

    fun onStaleCallbackObservedWithDeps(
        deps: ShadowDependencies,
        handle: ShadowAttemptHandle?,
        stage: String,
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ) {
        runCatching {
            val attemptId = handle?.shadowAttemptId ?: return@runCatching
            deps.diagnosticStore.recordEvent(
                SilentLoginShadowEvent(
                    timestamp = timeProvider(),
                    eventType = SilentLoginShadowEventType.STALE_CALLBACK_REJECTED,
                    shortAttemptId = SilentLoginShadowDiagnosticStore.shortenId(attemptId),
                    shortSessionId = SilentLoginShadowDiagnosticStore.shortenId(
                        deps.sessionRepository.currentSession.value.sessionId
                    ),
                    reason = "stale_service_seq:$stage"
                )
            )
        }.onFailure { error ->
            containError(deps, "onStaleCallbackObserved", error, timeProvider, logger)
        }
    }

    fun onTerminalCallbackIgnored(
        context: Context?,
        handle: ShadowAttemptHandle?,
        stage: String,
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ) {
        val deps = resolveDependenciesOrNull(context, logger = logger) ?: return
        onTerminalCallbackIgnoredWithDeps(deps, handle, stage, timeProvider, logger)
    }

    fun onTerminalCallbackIgnoredWithDeps(
        deps: ShadowDependencies,
        handle: ShadowAttemptHandle?,
        stage: String,
        timeProvider: () -> Long = { System.currentTimeMillis() },
        logger: (String) -> Unit = ::debugLog
    ) {
        runCatching {
            val current = deps.manager.currentAttempt.value ?: return@runCatching
            val attemptId = handle?.shadowAttemptId ?: current.attemptId
            if (current.attemptId != attemptId) return@runCatching
            deps.diagnosticStore.recordDuplicateTerminalCallbackIgnored(current.attemptId)
            deps.diagnosticStore.recordEvent(
                buildEvent(
                    timestamp = timeProvider(),
                    type = SilentLoginShadowEventType.TERMINAL_CALLBACK_IGNORED,
                    attempt = current,
                    reason = "already_terminal_${current.state.name}:$stage"
                )
            )
        }.onFailure { error ->
            containError(deps, "onTerminalCallbackIgnored", error, timeProvider, logger)
        }
    }

    private fun validateBoundAttempt(
        deps: ShadowDependencies,
        handle: ShadowAttemptHandle?,
        currentServiceAttemptSeq: Long,
        stage: String,
        timeProvider: () -> Long
    ): LoginAttempt? {
        if (handle == null) {
            deps.diagnosticStore.recordEvent(
                SilentLoginShadowEvent(
                    timestamp = timeProvider(),
                    eventType = SilentLoginShadowEventType.SHADOW_SKIPPED,
                    reason = "missing_handle:$stage"
                )
            )
            return null
        }

        if (handle.rejectedByPolicy || handle.shadowAttemptId == null) {
            return null
        }

        if (handle.serviceAttemptSeq != currentServiceAttemptSeq) {
            deps.diagnosticStore.recordEvent(
                SilentLoginShadowEvent(
                    timestamp = timeProvider(),
                    eventType = SilentLoginShadowEventType.STALE_CALLBACK_REJECTED,
                    shortAttemptId = SilentLoginShadowDiagnosticStore.shortenId(handle.shadowAttemptId),
                    shortSessionId = SilentLoginShadowDiagnosticStore.shortenId(
                        deps.sessionRepository.currentSession.value.sessionId
                    ),
                    reason = "stale_service_seq:$stage"
                )
            )
            return null
        }

        val current = deps.manager.currentAttempt.value
        if (current == null || current.attemptId != handle.shadowAttemptId) {
            deps.diagnosticStore.recordEvent(
                SilentLoginShadowEvent(
                    timestamp = timeProvider(),
                    eventType = SilentLoginShadowEventType.STALE_CALLBACK_REJECTED,
                    shortAttemptId = SilentLoginShadowDiagnosticStore.shortenId(handle.shadowAttemptId),
                    shortSessionId = SilentLoginShadowDiagnosticStore.shortenId(
                        deps.sessionRepository.currentSession.value.sessionId
                    ),
                    reason = "mismatched_attempt_id:$stage"
                )
            )
            return null
        }

        if (current.isTerminal) {
            deps.diagnosticStore.recordDuplicateTerminalCallbackIgnored(current.attemptId)
            deps.diagnosticStore.recordEvent(
                buildEvent(
                    timestamp = timeProvider(),
                    type = SilentLoginShadowEventType.TERMINAL_CALLBACK_IGNORED,
                    attempt = current,
                    reason = "already_terminal_${current.state.name}:$stage"
                )
            )
            return null
        }

        return current
    }

    private fun resolveSessionForAttemptStart(
        repositorySession: NetworkSession,
        fixedSsid: String,
        fixedProviderKey: String,
        portalUrlOrHost: String?
    ): NetworkSession {
        if (repositorySession.isWifiConnected &&
            repositorySession.ssid.isNotBlank() &&
            !repositorySession.isSsidMissing &&
            repositorySession.providerKey.isNotBlank()
        ) {
            return repositorySession
        }

        val cleanSsid = NetworkIdentityNormalizer.cleanSsid(fixedSsid)
        val derivedProvider = if (cleanSsid.isNotBlank()) {
            NetworkIdentityNormalizer.providerKey(cleanSsid)
        } else {
            val candidate = fixedProviderKey.trim()
            if (candidate.isNotBlank() && !NetworkIdentityNormalizer.isPortalUrlOrHost(candidate)) {
                candidate.uppercase(Locale.ROOT)
            } else {
                ""
            }
        }
        val safeHost = SilentLoginShadowDiagnosticStore.sanitizePortalHost(portalUrlOrHost).ifBlank { null }
        return NetworkSession(
            sessionId = repositorySession.sessionId,
            ssid = cleanSsid,
            providerKey = derivedProvider,
            gatewayHost = safeHost,
            isWifiConnected = cleanSsid.isNotBlank()
        )
    }

    private fun buildEvent(
        timestamp: Long,
        type: SilentLoginShadowEventType,
        attempt: LoginAttempt,
        portalHostOverride: String? = null,
        verificationEvidencesOverride: List<String>? = null,
        finalResult: String? = null,
        reason: String? = null,
        isWeakEvidenceSuccess: Boolean = false
    ): SilentLoginShadowEvent {
        return SilentLoginShadowEvent(
            timestamp = timestamp,
            eventType = type,
            shortAttemptId = SilentLoginShadowDiagnosticStore.shortenId(attempt.attemptId),
            shortSessionId = SilentLoginShadowDiagnosticStore.shortenId(attempt.sessionId),
            ssid = attempt.ssid,
            providerKey = attempt.providerKey,
            loginMode = attempt.mode.name,
            state = attempt.state.name,
            portalHost = (portalHostOverride ?: attempt.portalHost).orEmpty(),
            maskedCardCode = attempt.maskedCardCode,
            formDetected = attempt.formDetected,
            codeFilled = attempt.codeFilled,
            submitClicked = attempt.submitClicked,
            movedAwayFromLogin = attempt.movedAwayFromLogin,
            internetCheckPassed = attempt.internetCheckPassed,
            verificationEvidences = verificationEvidencesOverride ?: attempt.evidences.map { it.name },
            failureReason = attempt.failureReason?.name,
            finalResult = finalResult,
            reason = reason,
            isWeakEvidenceSuccess = isWeakEvidenceSuccess,
            alreadyAuthenticated = attempt.alreadyAuthenticated,
            shouldSaveLastCard = attempt.shouldSaveLastCard
        )
    }

    private fun containError(
        deps: ShadowDependencies,
        stage: String,
        error: Throwable,
        timeProvider: () -> Long,
        logger: (String) -> Unit
    ) {
        val safeType = error.javaClass.simpleName.ifBlank { "Exception" }
        logger("shadow_error_contained stage=$stage type=$safeType")
        runCatching {
            deps.diagnosticStore.recordEvent(
                SilentLoginShadowEvent(
                    timestamp = timeProvider(),
                    eventType = SilentLoginShadowEventType.SHADOW_ERROR_CONTAINED,
                    reason = "$stage:$safeType"
                )
            )
        }
    }

    private fun debugLog(message: String) {
        if (BuildConfig.DEBUG) {
            runCatching { Log.d(LOG_TAG, message) }
        }
    }
}
