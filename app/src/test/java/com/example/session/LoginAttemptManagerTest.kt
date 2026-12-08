package com.example.session

import com.example.session.diagnostics.LoginDiagnosticStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoginAttemptManagerTest {

    private fun createManager(
        onGenerateId: (() -> Unit)? = null
    ): Pair<LoginAttemptManager, () -> Unit> {
        var now = 10_000L
        var nextId = 0
        val diagnostics = LoginDiagnosticStore(
            timeProvider = { now },
            cardMasker = CardCodeRedactor::mask
        )
        val manager = LoginAttemptManager(
            timeProvider = { now },
            attemptIdGenerator = {
                onGenerateId?.invoke()
                "att-${++nextId}"
            },
            providerKeyResolver = NetworkIdentityNormalizer::providerKey,
            cardMasker = CardCodeRedactor::mask,
            diagnosticStore = diagnostics
        )
        return manager to { now += 1_000L }
    }

    private fun activeSession(sessionId: String = "sess-1"): NetworkSession = NetworkSession(
        sessionId = sessionId,
        ssid = "FADHA.NET_40",
        providerKey = "FADHA",
        networkHandle = 42L,
        portalUrl = "http://10.0.0.1/login",
        gatewayHost = "10.0.0.1",
        isWifiConnected = true,
        isCaptive = true,
        isValidated = false,
        discoverySource = NetworkDiscoverySource.NETWORK_CALLBACK,
        startedAt = 9_000L,
        lastUpdatedAt = 9_500L
    )

    @Test
    fun `happy path reaches SUCCESS only via VERIFYING with evidence and logs diagnostics`() {
        val (manager, advance) = createManager()

        val startResult = manager.startAttempt(
            session = activeSession(),
            cardCode = "9988776655",
            mode = LoginMode.SILENT
        )
        assertTrue(startResult is StartAttemptResult.Started)
        val started = (startResult as StartAttemptResult.Started).attempt
        assertEquals(LoginAttemptState.PREPARING, started.state)
        assertEquals("9988••55", started.maskedCardCode)
        assertFalse(started.toString().contains("9988776655"))

        // Cannot succeed before VERIFYING
        assertFalse(
            manager.completeSuccess(
                attemptId = started.attemptId,
                evidences = setOf(LoginVerificationEvidence.STATUS_PAGE_DOM)
            )
        )

        advance()
        assertTrue(manager.markLoadingPortal(started.attemptId))
        advance()
        assertTrue(manager.markFormDetected(started.attemptId, formDetected = true, codeFilled = false))
        advance()
        assertTrue(manager.markSubmitting(started.attemptId, codeFilled = true, submitClicked = true))

        // Still cannot jump straight from SUBMITTING to SUCCESS
        assertFalse(
            manager.completeSuccess(
                attemptId = started.attemptId,
                evidences = setOf(LoginVerificationEvidence.LOGOUT_BUTTON_PRESENT)
            )
        )

        advance()
        assertTrue(manager.markVerifying(started.attemptId, movedAwayFromLogin = true))

        // Empty evidences set is rejected
        assertFalse(
            manager.completeSuccess(
                attemptId = started.attemptId,
                evidences = emptySet()
            )
        )

        advance()
        assertTrue(
            manager.completeSuccess(
                attemptId = started.attemptId,
                evidences = setOf(
                    LoginVerificationEvidence.STATUS_PAGE_DOM,
                    LoginVerificationEvidence.BALANCE_OR_TIME_EXTRACTED
                ),
                balanceText = "1.5 GB",
                timeLeftText = "4h"
            )
        )

        val current = manager.currentAttempt.value!!
        assertEquals(LoginAttemptState.SUCCESS, current.state)
        assertTrue(current.isTerminal)
        assertEquals("1.5 GB", current.balanceText)
        assertEquals("4h", current.timeLeftText)
        assertTrue(current.result is LoginResult.Success)
        assertEquals(1, manager.attemptHistory.value.size)

        val events = manager.diagnosticStore.events.value
        assertEquals(1, events.size)
        assertEquals("9988••55", events.first().maskedCardCode)
        assertEquals(LoginAttemptState.SUCCESS, events.first().finalState)
    }

    @Test
    fun `failure classifies portal error and masks card code in rawPortalMessage`() {
        val (manager, advance) = createManager()
        val attempt = (
            manager.startAttempt(
                session = activeSession(),
                cardCode = "9988776655",
                mode = LoginMode.SILENT
            ) as StartAttemptResult.Started
            ).attempt

        advance()
        assertTrue(manager.markLoadingPortal(attempt.attemptId))
        advance()
        assertTrue(manager.markFormDetected(attempt.attemptId))
        advance()
        assertTrue(manager.markSubmitting(attempt.attemptId))
        advance()
        assertTrue(manager.markVerifying(attempt.attemptId))
        advance()

        assertTrue(
            manager.completeFailure(
                attemptId = attempt.attemptId,
                reason = LoginFailureReason.UNKNOWN,
                rawPortalMessage = "no more sessions are allowed for 9988776655"
            )
        )

        val failed = manager.currentAttempt.value!!
        assertEquals(LoginAttemptState.FAILURE, failed.state)
        assertEquals(LoginFailureReason.ALREADY_IN_USE, failed.failureReason)
        val result = failed.result as LoginResult.Failure
        assertEquals(LoginAttemptState.VERIFYING, result.failedAtState)
        assertFalse(result.rawPortalMessage.orEmpty().contains("9988776655"))
        assertTrue(result.rawPortalMessage.orEmpty().contains("9988••55"))
        assertFalse(failed.toString().contains("9988776655"))
    }

    @Test
    fun `default policy rejects second attempt without modifying current attempt`() {
        var generatedIds = 0
        val (manager, advance) = createManager(onGenerateId = { generatedIds++ })

        val first = (
            manager.startAttempt(
                session = activeSession("sess-1"),
                cardCode = "1111222233",
                mode = LoginMode.SILENT
            ) as StartAttemptResult.Started
            ).attempt
        assertTrue(manager.markLoadingPortal(first.attemptId))
        val snapshotBeforeSecondCall = manager.currentAttempt.value!!
        assertEquals(1, generatedIds)

        advance()
        // Default policy must be REJECT_NEW
        val secondResult = manager.startAttempt(
            session = activeSession("sess-2"),
            cardCode = "4444555566",
            mode = LoginMode.PREVIEW
        )

        assertTrue(secondResult is StartAttemptResult.Rejected)
        val rejected = secondResult as StartAttemptResult.Rejected
        assertEquals(first.attemptId, rejected.activeAttemptId)
        assertEquals(StartAttemptRejectionReason.ACTIVE_ATTEMPT_EXISTS, rejected.reason)
        assertFalse(rejected.toString().contains("4444555566"))

        // Current attempt remains intact, not cancelled, no extra ID generated, no history/diagnostic side effects
        assertEquals(snapshotBeforeSecondCall, manager.currentAttempt.value)
        assertEquals(LoginAttemptState.LOADING_PORTAL, manager.currentAttempt.value?.state)
        assertEquals(1, generatedIds)
        assertTrue(manager.attemptHistory.value.isEmpty())
        assertTrue(manager.diagnosticStore.events.value.isEmpty())
    }

    @Test
    fun `explicit cancel policy cancels first and isolates stale callbacks`() {
        val (manager, advance) = createManager()

        val first = (
            manager.startAttempt(
                session = activeSession("sess-1"),
                cardCode = "1111222233",
                mode = LoginMode.SILENT
            ) as StartAttemptResult.Started
            ).attempt
        assertTrue(manager.markLoadingPortal(first.attemptId))

        advance()
        val secondResult = manager.startAttempt(
            session = activeSession("sess-2"),
            cardCode = "4444555566",
            mode = LoginMode.PREVIEW,
            policy = ActiveAttemptPolicy.CANCEL_CURRENT_AND_START_NEW
        )
        assertTrue(secondResult is StartAttemptResult.Started)
        val second = (secondResult as StartAttemptResult.Started).attempt

        // First attempt archived once as CANCELLED and recorded once in diagnostics
        val history = manager.attemptHistory.value
        assertEquals(1, history.size)
        assertEquals(first.attemptId, history[0].attemptId)
        assertEquals(LoginAttemptState.CANCELLED, history[0].state)
        assertEquals(LoginFailureReason.USER_CANCELLED, history[0].failureReason)
        assertEquals(1, manager.diagnosticStore.events.value.size)
        assertEquals(LoginAttemptState.CANCELLED, manager.diagnosticStore.events.value.single().finalState)

        // Stale callbacks for first attempt must be rejected
        assertFalse(manager.markFormDetected(first.attemptId))
        assertFalse(manager.markSubmitting(first.attemptId))
        assertFalse(manager.markVerifying(first.attemptId))
        assertFalse(
            manager.completeSuccess(
                first.attemptId,
                setOf(LoginVerificationEvidence.STATUS_PAGE_DOM)
            )
        )
        assertFalse(manager.completeFailure(first.attemptId, LoginFailureReason.TIMEOUT))
        assertFalse(manager.cancelAttempt(first.attemptId))

        // Second attempt remains intact in PREPARING
        val active = manager.currentAttempt.value!!
        assertEquals(second.attemptId, active.attemptId)
        assertEquals(LoginAttemptState.PREPARING, active.state)
        assertNull(active.failureReason)
    }

    @Test
    fun `needs user action transitions smoothly to verifying and success`() {
        val (manager, advance) = createManager()

        val attempt = (
            manager.startAttempt(
                session = activeSession(),
                cardCode = "9988776655",
                mode = LoginMode.PREVIEW
            ) as StartAttemptResult.Started
            ).attempt
        advance()
        assertTrue(manager.markLoadingPortal(attempt.attemptId))
        advance()
        assertTrue(
            manager.markNeedsUserAction(
                attemptId = attempt.attemptId,
                reason = LoginFailureReason.FORM_NOT_FOUND,
                userMessage = "يرجى إكمال التحقق يدوياً"
            )
        )

        val waiting = manager.currentAttempt.value!!
        assertEquals(LoginAttemptState.NEEDS_USER_ACTION, waiting.state)
        assertTrue(waiting.result is LoginResult.NeedsUserAction)

        advance()
        assertTrue(manager.markVerifying(attempt.attemptId, movedAwayFromLogin = true))
        advance()
        assertTrue(
            manager.completeSuccess(
                attemptId = attempt.attemptId,
                evidences = setOf(LoginVerificationEvidence.REAL_INTERNET_CONFIRMED)
            )
        )

        val completed = manager.currentAttempt.value!!
        assertEquals(LoginAttemptState.SUCCESS, completed.state)
        assertNotNull(completed.finishedAt)
        assertTrue(completed.internetCheckPassed == true)
    }
}
