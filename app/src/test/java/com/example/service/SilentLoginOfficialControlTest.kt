package com.example.service

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.KartiApplication
import com.example.data.local.LastCardByProviderStore
import com.example.session.CardCodeRedactor
import com.example.session.LoginAttemptManager
import com.example.session.LoginAttemptState
import com.example.session.LoginFailureReason
import com.example.session.LoginMode
import com.example.session.LoginResult
import com.example.session.LoginVerificationEvidence
import com.example.session.NetworkSessionRepository
import com.example.session.diagnostics.LastCardDiagnosticStore
import com.example.session.diagnostics.SilentLoginShadowDiagnosticStore
import com.example.session.diagnostics.SilentLoginShadowEventType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SilentLoginOfficialControlTest {

    private lateinit var app: KartiApplication

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.networkSessionRepository.reset()
        app.loginAttemptManager.reset()
        app.silentLoginShadowDiagnosticStore.clear()
        app.shadowDiagnosticStore.clear()
        LastCardDiagnosticStore.resetInstanceForTesting()
        PortalSuccessNotificationHelper.resetForTesting()
        app.getSharedPreferences(LastCardByProviderStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    private fun newIsolatedDeps(
        nowProvider: () -> Long = { TimeUnit.HOURS.toMillis(48) }
    ): SilentLoginAttemptShadowBridge.ShadowDependencies {
        var nextId = 0
        val manager = LoginAttemptManager(
            timeProvider = nowProvider,
            attemptIdGenerator = { "official-${++nextId}" },
            cardMasker = CardCodeRedactor::mask
        )
        val repo = NetworkSessionRepository(timeProvider = nowProvider)
        val diagStore = SilentLoginShadowDiagnosticStore(timeProvider = nowProvider)
        return SilentLoginAttemptShadowBridge.ShadowDependencies(
            manager = manager,
            sessionRepository = repo,
            diagnosticStore = diagStore
        )
    }

    @Test
    fun `01 full silent success flow commits LoginResult Success and Official Control diagnostics`() {
        val deps = newIsolatedDeps()
        deps.sessionRepository.onWifiAvailable(
            networkHandle = 10L,
            ssid = "FADHA.NET_41 5G",
            isCaptive = true,
            portalUrl = "http://c.net/login"
        )
        val handle = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(
            deps = deps,
            serviceAttemptSeq = 1L,
            cardCode = "50118826",
            fixedSsid = "FADHA.NET_41 5G"
        )
        SilentLoginAttemptShadowBridge.onLoadingPortalWithDeps(deps, handle, 1L, "http://c.net/login")
        SilentLoginAttemptShadowBridge.onFormDetectedAndFilledWithDeps(deps, handle, 1L)
        SilentLoginAttemptShadowBridge.onSubmittingWithDeps(deps, handle, 1L, "http://c.net/login")
        SilentLoginAttemptShadowBridge.onVerifyingWithDeps(deps, handle, 1L, movedAwayFromLogin = true)

        val transition = SilentLoginAttemptShadowBridge.commitOfficialSuccessWithDeps(
            deps = deps,
            handle = handle,
            currentServiceAttemptSeq = 1L,
            portalUrlOrHost = "http://c.net/status",
            balanceText = "4 GB",
            timeLeftText = "6h",
            hasStatusPageDom = true,
            hasLogoutControl = true,
            hasBalanceData = true,
            isKnownSuccessUrl = true,
            internetCheckPassed = true,
            cardCodeToRedact = "50118826"
        )

        assertTrue(transition.accepted)
        val result = transition.result as LoginResult.Success
        assertEquals("5011••26", result.maskedCardCode)
        assertEquals("FADHA", result.providerKey)
        assertTrue(result.evidences.contains(LoginVerificationEvidence.COMBINED_SIGNALS))

        val snap = deps.diagnosticStore.snapshot.value
        assertEquals("Official Control", snap.monitoringMode)
        assertTrue(snap.controlsLogin)
        assertEquals("LoginAttemptManager", snap.officialResultSource)
        assertEquals("SUCCESS", snap.finalResult)
    }

    @Test
    fun `02 fill without submit stays in FORM_DETECTED with submitClicked false and no save`() {
        val deps = newIsolatedDeps()
        val handle = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(deps, 1L, "50118826", "FADHA.NET_41")
        SilentLoginAttemptShadowBridge.onLoadingPortalWithDeps(deps, handle, 1L, "http://c.net/login")
        SilentLoginAttemptShadowBridge.onFormDetectedAndFilledWithDeps(deps, handle, 1L, true, true)

        val attempt = deps.manager.currentAttempt.value!!
        assertEquals(LoginAttemptState.FORM_DETECTED, attempt.state)
        assertTrue(attempt.formDetected)
        assertTrue(attempt.codeFilled)
        assertFalse(attempt.submitClicked)
        assertNull(attempt.submittedAt)
    }

    @Test
    fun `03 direct transition from FORM_DETECTED or SUBMITTING to SUCCESS is blocked without VERIFYING`() {
        val deps = newIsolatedDeps()
        val handle = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(deps, 1L, "50118826", "FADHA.NET_41")
        SilentLoginAttemptShadowBridge.onLoadingPortalWithDeps(deps, handle, 1L, "http://c.net/login")
        SilentLoginAttemptShadowBridge.onFormDetectedAndFilledWithDeps(deps, handle, 1L)

        val fromForm = SilentLoginAttemptShadowBridge.commitOfficialSuccessWithDeps(
            deps = deps,
            handle = handle,
            currentServiceAttemptSeq = 1L,
            hasStatusPageDom = true
        )
        assertFalse(fromForm.accepted)
        assertEquals(LoginAttemptState.FORM_DETECTED, deps.manager.currentAttempt.value?.state)

        SilentLoginAttemptShadowBridge.onSubmittingWithDeps(deps, handle, 1L)
        val fromSubmitting = SilentLoginAttemptShadowBridge.commitOfficialSuccessWithDeps(
            deps = deps,
            handle = handle,
            currentServiceAttemptSeq = 1L,
            hasLogoutControl = true
        )
        assertFalse(fromSubmitting.accepted)
        assertEquals(LoginAttemptState.SUBMITTING, deps.manager.currentAttempt.value?.state)
    }

    @Test
    fun `04 weak signal URL redirect to index html or c net alone becomes UNVERIFIED_AFTER_SUBMIT Failure`() {
        val deps = newIsolatedDeps()
        val handle = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(deps, 1L, "50118826", "SPIDER. NET_47_4G")
        SilentLoginAttemptShadowBridge.onLoadingPortalWithDeps(deps, handle, 1L, "http://c.net/login")
        SilentLoginAttemptShadowBridge.onFormDetectedAndFilledWithDeps(deps, handle, 1L)
        SilentLoginAttemptShadowBridge.onSubmittingWithDeps(deps, handle, 1L)
        SilentLoginAttemptShadowBridge.onVerifyingWithDeps(deps, handle, 1L, movedAwayFromLogin = true)

        val transition = SilentLoginAttemptShadowBridge.commitOfficialSuccessWithDeps(
            deps = deps,
            handle = handle,
            currentServiceAttemptSeq = 1L,
            portalUrlOrHost = "http://c.net/index.html",
            hasStatusPageDom = false,
            hasLogoutControl = false,
            hasBalanceData = false,
            isKnownSuccessUrl = true,
            internetCheckPassed = false
        )

        assertTrue(transition.accepted)
        val failure = transition.result as LoginResult.Failure
        assertEquals(LoginFailureReason.UNVERIFIED_AFTER_SUBMIT, failure.reason)
        assertEquals("تعذر تأكيد نجاح الدخول", failure.userMessage)
        assertEquals("FAILURE", deps.diagnosticStore.snapshot.value.finalResult)
        assertEquals("SKIPPED", deps.diagnosticStore.snapshot.value.saveLastCardResult)
        assertTrue(
            deps.diagnosticStore.events.value.any {
                it.eventType == SilentLoginShadowEventType.SUCCESS_OBSERVED_WITH_WEAK_EVIDENCE
            }
        )
    }

    @Test
    fun `05 JS error or no evidence after submit closes officially as UNVERIFIED_AFTER_SUBMIT with SKIPPED save`() {
        val deps = newIsolatedDeps()
        val handle = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(deps, 1L, "50118826", "FADHA.NET_41")
        SilentLoginAttemptShadowBridge.onLoadingPortalWithDeps(deps, handle, 1L)
        SilentLoginAttemptShadowBridge.onFormDetectedAndFilledWithDeps(deps, handle, 1L)
        SilentLoginAttemptShadowBridge.onSubmittingWithDeps(deps, handle, 1L)
        SilentLoginAttemptShadowBridge.onVerifyingWithDeps(deps, handle, 1L)

        val transition = SilentLoginAttemptShadowBridge.commitOfficialFailureWithDeps(
            deps = deps,
            handle = handle,
            currentServiceAttemptSeq = 1L,
            explicitReason = LoginFailureReason.UNVERIFIED_AFTER_SUBMIT,
            rawPortalMessage = "js_inspector_error",
            userMessageOverride = "تعذر تأكيد نجاح الدخول"
        )

        assertTrue(transition.accepted)
        val failure = transition.result as LoginResult.Failure
        assertEquals(LoginFailureReason.UNVERIFIED_AFTER_SUBMIT, failure.reason)
        assertEquals("تعذر تأكيد نجاح الدخول", failure.userMessage)
        assertEquals("SKIPPED", deps.diagnosticStore.snapshot.value.saveLastCardResult)
    }

    @Test
    fun `06 strong evidence without balance keeps LoginResult Success and sets balanceSource NONE`() {
        val deps = newIsolatedDeps()
        val handle = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(deps, 1L, "50118826", "FADHA.NET_41")
        SilentLoginAttemptShadowBridge.onLoadingPortalWithDeps(deps, handle, 1L)
        SilentLoginAttemptShadowBridge.onFormDetectedAndFilledWithDeps(deps, handle, 1L)
        SilentLoginAttemptShadowBridge.onSubmittingWithDeps(deps, handle, 1L)
        SilentLoginAttemptShadowBridge.onVerifyingWithDeps(deps, handle, 1L)

        val transition = SilentLoginAttemptShadowBridge.commitOfficialSuccessWithDeps(
            deps = deps,
            handle = handle,
            currentServiceAttemptSeq = 1L,
            portalUrlOrHost = "http://c.net/status",
            balanceText = "",
            timeLeftText = "",
            hasStatusPageDom = true,
            hasLogoutControl = true
        )
        assertTrue(transition.accepted)
        assertTrue(transition.result is LoginResult.Success)

        deps.diagnosticStore.recordBalanceObservation(
            balanceText = "",
            timeLeftText = "",
            loginMode = LoginMode.SILENT.name,
            attemptId = transition.attempt!!.attemptId,
            ssid = "FADHA.NET_41",
            providerKey = "FADHA"
        )
        val snap = deps.diagnosticStore.snapshot.value
        assertEquals("NONE", snap.balanceSource)
        assertEquals("", snap.balanceSummary)
        assertTrue(
            deps.diagnosticStore.events.value.any {
                it.eventType == SilentLoginShadowEventType.BALANCE_NOT_AVAILABLE
            }
        )
    }

    @Test
    fun `07 strong evidence with balance and time sets balanceSource DOM and BALANCE_EXTRACTED`() {
        val deps = newIsolatedDeps()
        val handle = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(deps, 1L, "50118826", "FADHA.NET_41")
        SilentLoginAttemptShadowBridge.onLoadingPortalWithDeps(deps, handle, 1L)
        SilentLoginAttemptShadowBridge.onFormDetectedAndFilledWithDeps(deps, handle, 1L)
        SilentLoginAttemptShadowBridge.onSubmittingWithDeps(deps, handle, 1L)
        SilentLoginAttemptShadowBridge.onVerifyingWithDeps(deps, handle, 1L)

        val transition = SilentLoginAttemptShadowBridge.commitOfficialSuccessWithDeps(
            deps = deps,
            handle = handle,
            currentServiceAttemptSeq = 1L,
            balanceText = "2.5 GB",
            timeLeftText = "4h",
            hasBalanceData = true
        )
        assertTrue(transition.accepted)
        val result = transition.result as LoginResult.Success
        assertEquals("2.5 GB", result.balanceText)
        assertEquals("4h", result.timeLeftText)

        deps.diagnosticStore.recordBalanceObservation(
            balanceText = "2.5 GB",
            timeLeftText = "4h",
            loginMode = LoginMode.SILENT.name,
            attemptId = transition.attempt!!.attemptId
        )
        val snap = deps.diagnosticStore.snapshot.value
        assertEquals("DOM", snap.balanceSource)
        assertEquals("2.5 GB • 4h", snap.balanceSummary)
    }

    @Test
    fun `08 STATUS_URL_REDIRECT alone rejected for SILENT but accepted with REAL_INTERNET_CONFIRMED as COMBINED_SIGNALS`() {
        val deps = newIsolatedDeps()
        val h1 = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(deps, 1L, "50118826", "FADHA.NET_41")
        SilentLoginAttemptShadowBridge.onLoadingPortalWithDeps(deps, h1, 1L)
        SilentLoginAttemptShadowBridge.onSubmittingWithDeps(deps, h1, 1L)
        SilentLoginAttemptShadowBridge.onVerifyingWithDeps(deps, h1, 1L, movedAwayFromLogin = true)

        assertNull(
            deps.manager.completeSuccessResult(
                attemptId = h1.shadowAttemptId!!,
                evidences = setOf(LoginVerificationEvidence.STATUS_URL_REDIRECT)
            )
        )

        val t2 = SilentLoginAttemptShadowBridge.commitOfficialSuccessWithDeps(
            deps = deps,
            handle = h1,
            currentServiceAttemptSeq = 1L,
            isKnownSuccessUrl = true,
            internetCheckPassed = true,
            hasStatusPageDom = true
        )
        assertTrue(t2.accepted)
        val res = t2.result as LoginResult.Success
        assertTrue(res.evidences.contains(LoginVerificationEvidence.COMBINED_SIGNALS))
    }

    @Test
    fun `09 already authenticated pre-submit produces LoginResult AlreadyAuthenticated with zero save and cardSubmitted false`() {
        val deps = newIsolatedDeps()
        val handle = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(deps, 1L, "50118826", "#__FADHAA.NET_16")
        SilentLoginAttemptShadowBridge.onLoadingPortalWithDeps(deps, handle, 1L, "http://c.net/status")

        val transition = SilentLoginAttemptShadowBridge.commitOfficialAlreadyAuthenticatedWithDeps(
            deps = deps,
            handle = handle,
            currentServiceAttemptSeq = 1L,
            portalUrlOrHost = "http://c.net/status",
            balanceText = "1.5 GB",
            hasStatusPage = true,
            hasLogoutControl = true,
            hasBalanceData = true,
            cardCodeToRedact = "50118826"
        )

        assertTrue(transition.accepted)
        val result = transition.result as LoginResult.AlreadyAuthenticated
        assertFalse(result.cardSubmitted)
        assertFalse(result.shouldSaveLastCard)
        assertEquals("SKIPPED", deps.diagnosticStore.snapshot.value.saveLastCardResult)
    }

    @Test
    fun `10 invalid card Arabic and English phrases classify as INVALID_CARD incl user not found`() {
        val phrases = listOf(
            "invalid username or password",
            "user not found",
            "الكرت غير موجود",
            "المستخدم غير موجود",
            "رقم الكرت غير صحيح"
        )
        for (phrase in phrases) {
            val deps = newIsolatedDeps()
            val h = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(deps, 1L, "50118826", "FADHA.NET_41")
            SilentLoginAttemptShadowBridge.onLoadingPortalWithDeps(deps, h, 1L)
            val transition = SilentLoginAttemptShadowBridge.commitOfficialFailureWithDeps(
                deps = deps,
                handle = h,
                currentServiceAttemptSeq = 1L,
                rawPortalMessage = phrase
            )
            assertEquals("Failed for '$phrase'", LoginFailureReason.INVALID_CARD, (transition.result as LoginResult.Failure).reason)
        }
    }

    @Test
    fun `11 expired card no balance time exhausted already in use classify accurately`() {
        val mapping = listOf(
            "انتهت صلاحية الكرت" to LoginFailureReason.EXPIRED_CARD,
            "انتهى الرصيد" to LoginFailureReason.NO_BALANCE,
            "uptime limit reached" to LoginFailureReason.TIME_EXHAUSTED,
            "no more sessions are allowed" to LoginFailureReason.ALREADY_IN_USE
        )
        for ((raw, expected) in mapping) {
            val deps = newIsolatedDeps()
            val h = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(deps, 1L, "50118826", "FADHA.NET_41")
            SilentLoginAttemptShadowBridge.onLoadingPortalWithDeps(deps, h, 1L)
            val transition = SilentLoginAttemptShadowBridge.commitOfficialFailureWithDeps(
                deps = deps,
                handle = h,
                currentServiceAttemptSeq = 1L,
                rawPortalMessage = raw
            )
            assertEquals(expected, (transition.result as LoginResult.Failure).reason)
        }
    }

    @Test
    fun `12 form not found submit button not found unreachable timeout no internet unknown classify accurately`() {
        val reasons = listOf(
            LoginFailureReason.FORM_NOT_FOUND to "form_missing",
            LoginFailureReason.SUBMIT_BUTTON_NOT_FOUND to "button_missing",
            LoginFailureReason.PORTAL_UNREACHABLE to "net::ERR_CONNECTION_REFUSED",
            LoginFailureReason.TIMEOUT to "timed_out",
            LoginFailureReason.CONNECTED_NO_INTERNET to "no internet",
            LoginFailureReason.UNKNOWN to "unexpected unrecognized response"
        )
        for ((expectedReason, raw) in reasons) {
            val deps = newIsolatedDeps()
            val h = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(deps, 1L, "50118826", "FADHA.NET_41")
            SilentLoginAttemptShadowBridge.onLoadingPortalWithDeps(deps, h, 1L)
            val transition = SilentLoginAttemptShadowBridge.commitOfficialFailureWithDeps(
                deps = deps,
                handle = h,
                currentServiceAttemptSeq = 1L,
                explicitReason = expectedReason,
                rawPortalMessage = raw
            )
            assertEquals(expectedReason, (transition.result as LoginResult.Failure).reason)
        }
    }

    @Test
    fun `13 duplicate commitOfficialSuccess callbacks increment duplicateTerminalCallbacksIgnored and reject second transition`() {
        val deps = newIsolatedDeps()
        val h = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(deps, 1L, "50118826", "FADHA.NET_41")
        SilentLoginAttemptShadowBridge.onLoadingPortalWithDeps(deps, h, 1L)
        SilentLoginAttemptShadowBridge.onFormDetectedAndFilledWithDeps(deps, h, 1L)
        SilentLoginAttemptShadowBridge.onSubmittingWithDeps(deps, h, 1L)
        SilentLoginAttemptShadowBridge.onVerifyingWithDeps(deps, h, 1L)

        val first = SilentLoginAttemptShadowBridge.commitOfficialSuccessWithDeps(deps, h, 1L, hasLogoutControl = true)
        val second = SilentLoginAttemptShadowBridge.commitOfficialSuccessWithDeps(deps, h, 1L, hasStatusPageDom = true)

        assertTrue(first.accepted)
        assertFalse(second.accepted)
        assertTrue(second.rejectedAsDuplicateOrStale)
        assertEquals(1, deps.diagnosticStore.snapshot.value.duplicateTerminalCallbacksIgnored)
    }

    @Test
    fun `14 late failure or cancel after SUCCESS is rejected and never overwrites LoginResult Success`() {
        val deps = newIsolatedDeps()
        val h = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(deps, 1L, "50118826", "FADHA.NET_41")
        SilentLoginAttemptShadowBridge.onLoadingPortalWithDeps(deps, h, 1L)
        SilentLoginAttemptShadowBridge.onSubmittingWithDeps(deps, h, 1L)
        SilentLoginAttemptShadowBridge.onVerifyingWithDeps(deps, h, 1L)

        val win = SilentLoginAttemptShadowBridge.commitOfficialSuccessWithDeps(deps, h, 1L, hasLogoutControl = true)
        assertTrue(win.accepted)

        val lateFail = SilentLoginAttemptShadowBridge.commitOfficialFailureWithDeps(deps, h, 1L, LoginFailureReason.TIMEOUT)
        SilentLoginAttemptShadowBridge.onCancelledObservedWithDeps(deps, h, 1L, "service_destroyed")

        assertFalse(lateFail.accepted)
        assertEquals(LoginAttemptState.SUCCESS, deps.manager.currentAttempt.value?.state)
        assertEquals(2, deps.diagnosticStore.snapshot.value.duplicateTerminalCallbacksIgnored)
    }

    @Test
    fun `15 late success after FAILURE is rejected and never overwrites LoginResult Failure`() {
        val deps = newIsolatedDeps()
        val h = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(deps, 1L, "50118826", "FADHA.NET_41")
        SilentLoginAttemptShadowBridge.onLoadingPortalWithDeps(deps, h, 1L)
        val fail = SilentLoginAttemptShadowBridge.commitOfficialFailureWithDeps(deps, h, 1L, rawPortalMessage = "الكرت غير موجود")
        assertTrue(fail.accepted)

        val lateSuccess = SilentLoginAttemptShadowBridge.commitOfficialSuccessWithDeps(deps, h, 1L, hasLogoutControl = true)
        assertFalse(lateSuccess.accepted)
        assertEquals(LoginAttemptState.FAILURE, deps.manager.currentAttempt.value?.state)
        assertEquals(1, deps.diagnosticStore.snapshot.value.duplicateTerminalCallbacksIgnored)
    }

    @Test
    fun `16 stale callback with mismatched attemptSeq or attemptId is rejected as STALE_CALLBACK_REJECTED`() {
        val deps = newIsolatedDeps()
        val h1 = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(deps, 1L, "50118826", "FADHA.NET_41")
        SilentLoginAttemptShadowBridge.onCancelledObservedWithDeps(deps, h1, 1L, "superseded")

        val h2 = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(deps, 2L, "67239994", "SPIDER. NET_47_4G")
        SilentLoginAttemptShadowBridge.onLoadingPortalWithDeps(deps, h2, 2L)

        val stale = SilentLoginAttemptShadowBridge.commitOfficialFailureWithDeps(
            deps = deps,
            handle = h1,
            currentServiceAttemptSeq = 2L,
            explicitReason = LoginFailureReason.TIMEOUT
        )
        assertFalse(stale.accepted)
        assertEquals(h2.shadowAttemptId, deps.manager.currentAttempt.value?.attemptId)
        assertTrue(
            deps.diagnosticStore.events.value.any {
                it.eventType == SilentLoginShadowEventType.STALE_CALLBACK_REJECTED
            }
        )
    }

    @Test
    fun `17 concurrent second start follows REJECT_NEW preserving active attempt without resetting`() {
        val deps = newIsolatedDeps()
        val h1 = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(deps, 1L, "50118826", "FADHA.NET_41")
        SilentLoginAttemptShadowBridge.onLoadingPortalWithDeps(deps, h1, 1L)

        val h2 = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(deps, 2L, "99887766", "SPIDER. NET_47_4G")
        assertTrue(h2.rejectedByPolicy)
        assertNull(h2.shadowAttemptId)
        assertEquals(h1.shadowAttemptId, deps.manager.currentAttempt.value?.attemptId)
        assertEquals(LoginAttemptState.LOADING_PORTAL, deps.manager.currentAttempt.value?.state)
    }
}
