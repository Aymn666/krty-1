package com.example.service

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.KartiApplication
import com.example.data.local.LastCardByProviderStore
import com.example.session.ActiveAttemptPolicy
import com.example.session.CardCodeRedactor
import com.example.session.LoginAttemptManager
import com.example.session.LoginAttemptState
import com.example.session.LoginFailureReason
import com.example.session.LoginMode
import com.example.session.LoginResult
import com.example.session.LoginVerificationEvidence
import com.example.session.NetworkDiscoverySource
import com.example.session.NetworkSessionRepository
import com.example.session.StartAttemptResult
import com.example.session.diagnostics.LastCardDiagnosticStore
import com.example.session.diagnostics.SilentLoginShadowDiagnosticStore
import com.example.session.diagnostics.SilentLoginShadowEvent
import com.example.session.diagnostics.SilentLoginShadowEventType
import com.example.ui.screens.NetworkSessionDiagnosticsDialog
import com.example.ui.theme.KartiTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SilentLoginShadowBridgeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: KartiApplication

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.networkSessionRepository.reset()
        app.loginAttemptManager.reset()
        app.silentLoginShadowDiagnosticStore.clear()
        app.shadowDiagnosticStore.clear()
        LastCardDiagnosticStore.resetInstanceForTesting()
        app.getSharedPreferences(LastCardByProviderStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        CardDispatchCoordinator.updateDetectedNetwork(app, "")
        CardDispatchCoordinator.clearSilentLoginState()
    }

    private fun newIsolatedDeps(
        nowProvider: () -> Long = { TimeUnit.HOURS.toMillis(48) }
    ): SilentLoginAttemptShadowBridge.ShadowDependencies {
        var nextId = 0
        val manager = LoginAttemptManager(
            timeProvider = nowProvider,
            attemptIdGenerator = { "att-${++nextId}" },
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
    fun `application holds single lazy loginAttemptManager and silentLoginShadowDiagnosticStore`() {
        val wrapper = ContextWrapper(app)
        val deps1 = SilentLoginAttemptShadowBridge.resolveDependenciesOrNull(app)
        val deps2 = SilentLoginAttemptShadowBridge.resolveDependenciesOrNull(wrapper)

        assertNotNull(deps1)
        assertNotNull(deps2)
        assertSame(app.loginAttemptManager, deps1!!.manager)
        assertSame(deps1.manager, deps2!!.manager)
        assertSame(app.silentLoginShadowDiagnosticStore, deps1.diagnosticStore)
        assertSame(deps1.diagnosticStore, deps2.diagnosticStore)
    }

    @Test
    fun `unexpected non-KartiApplication context skips safely without fallback manager`() {
        val foreignContext = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
        }
        val isolatedStore = SilentLoginShadowDiagnosticStore(timeProvider = { 10_000L })

        val handle = SilentLoginAttemptShadowBridge.onAttemptStarted(
            context = foreignContext,
            serviceAttemptSeq = 1L,
            cardCode = "50118826",
            fixedSsid = "FADHA.NET_41",
            fallbackDiagnosticStore = isolatedStore
        )

        assertNull(handle.shadowAttemptId)
        assertEquals("unexpected_context", handle.skippedReason)
        assertNull(app.loginAttemptManager.currentAttempt.value)
        assertEquals(
            listOf(SilentLoginShadowEventType.SHADOW_SKIPPED),
            isolatedStore.events.value.map { it.eventType }
        )
        assertEquals("unexpected_context", isolatedStore.events.value.single().reason)
    }

    @Test
    fun `full silent login happy path records complete lifecycle and verification evidence`() {
        var now = 20_000L
        val deps = newIsolatedDeps { now }
        deps.sessionRepository.onWifiAvailable(
            networkHandle = 50L,
            ssid = "FADHA.NET_41 5G",
            isCaptive = true,
            isValidated = false,
            portalUrl = "http://c.net/login?dst=http://example.com",
            gatewayHost = "c.net"
        )

        val handle = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(
            deps = deps,
            serviceAttemptSeq = 1L,
            cardCode = "50118826",
            fixedSsid = "FADHA.NET_41 5G",
            fixedProviderKey = "FADHA",
            portalUrlOrHost = "http://c.net/login?user=50118826",
            timeProvider = { now }
        )
        assertNotNull(handle.shadowAttemptId)

        now += 200L
        SilentLoginAttemptShadowBridge.onLoadingPortalWithDeps(
            deps = deps,
            handle = handle,
            currentServiceAttemptSeq = 1L,
            portalUrlOrHost = "http://c.net/login?foo=bar",
            timeProvider = { now }
        )
        now += 300L
        SilentLoginAttemptShadowBridge.onFormDetectedAndFilledWithDeps(
            deps = deps,
            handle = handle,
            currentServiceAttemptSeq = 1L,
            formDetected = true,
            codeFilled = true,
            portalUrlOrHost = "http://c.net/login",
            timeProvider = { now }
        )
        now += 100L
        SilentLoginAttemptShadowBridge.onSubmittingWithDeps(
            deps = deps,
            handle = handle,
            currentServiceAttemptSeq = 1L,
            portalUrlOrHost = "http://c.net/login",
            timeProvider = { now }
        )
        now += 3_000L
        SilentLoginAttemptShadowBridge.onVerifyingWithDeps(
            deps = deps,
            handle = handle,
            currentServiceAttemptSeq = 1L,
            movedAwayFromLogin = true,
            internetCheckPassed = true,
            portalUrlOrHost = "http://c.net/status",
            timeProvider = { now }
        )
        now += 500L
        SilentLoginAttemptShadowBridge.onSuccessObservedWithDeps(
            deps = deps,
            handle = handle,
            currentServiceAttemptSeq = 1L,
            portalUrlOrHost = "http://c.net/status?token=secret",
            balanceText = "2 GB",
            timeLeftText = "5h",
            hasStatusPageDom = true,
            hasLogoutControl = true,
            hasBalanceData = true,
            isKnownSuccessUrl = true,
            internetCheckPassed = true,
            cardCodeToRedact = "50118826",
            timeProvider = { now }
        )

        val finalAttempt = deps.manager.currentAttempt.value!!
        assertEquals(LoginAttemptState.SUCCESS, finalAttempt.state)
        assertTrue(finalAttempt.evidences.contains(LoginVerificationEvidence.STATUS_PAGE_DOM))
        assertTrue(finalAttempt.evidences.contains(LoginVerificationEvidence.LOGOUT_BUTTON_PRESENT))
        assertTrue(finalAttempt.evidences.contains(LoginVerificationEvidence.BALANCE_OR_TIME_EXTRACTED))
        assertTrue(finalAttempt.evidences.contains(LoginVerificationEvidence.STATUS_URL_REDIRECT))
        assertTrue(finalAttempt.evidences.contains(LoginVerificationEvidence.REAL_INTERNET_CONFIRMED))

        val snap = deps.diagnosticStore.snapshot.value
        assertEquals("Official Control", snap.monitoringMode)
        assertTrue(snap.controlsLogin)
        assertEquals("LoginAttemptManager", snap.officialResultSource)
        assertEquals("FADHA.NET_41 5G", snap.ssid)
        assertEquals("FADHA", snap.providerKey)
        assertEquals("c.net", snap.portalHost)
        assertEquals("5011••26", snap.maskedCardCode)
        assertTrue(snap.formDetected)
        assertTrue(snap.codeFilled)
        assertTrue(snap.submitClicked)
        assertEquals("SUCCESS", snap.finalResult)

        val types = deps.diagnosticStore.events.value.map { it.eventType }
        assertEquals(
            listOf(
                SilentLoginShadowEventType.ATTEMPT_STARTED,
                SilentLoginShadowEventType.LOADING_PORTAL,
                SilentLoginShadowEventType.FORM_DETECTED,
                SilentLoginShadowEventType.CODE_FILLED,
                SilentLoginShadowEventType.SUBMITTING,
                SilentLoginShadowEventType.VERIFYING,
                SilentLoginShadowEventType.SUCCESS_OBSERVED
            ),
            types
        )
        assertFalse(deps.diagnosticStore.exportSafeSummary().contains("50118826"))
    }

    @Test
    fun `fill without submit stays in FORM_DETECTED and does not set submitClicked`() {
        val deps = newIsolatedDeps()
        val handle = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(
            deps = deps,
            serviceAttemptSeq = 1L,
            cardCode = "50118826",
            fixedSsid = "FADHA.NET_41"
        )
        SilentLoginAttemptShadowBridge.onLoadingPortalWithDeps(deps, handle, 1L, "http://c.net/login")
        SilentLoginAttemptShadowBridge.onFormDetectedAndFilledWithDeps(
            deps = deps,
            handle = handle,
            currentServiceAttemptSeq = 1L,
            formDetected = true,
            codeFilled = true
        )

        val attempt = deps.manager.currentAttempt.value!!
        assertEquals(LoginAttemptState.FORM_DETECTED, attempt.state)
        assertTrue(attempt.formDetected)
        assertTrue(attempt.codeFilled)
        assertFalse(attempt.submitClicked)
        assertFalse(deps.diagnosticStore.snapshot.value.submitClicked)
    }

    @Test
    fun `cannot skip VERIFYING to reach SUCCESS directly`() {
        val deps = newIsolatedDeps()
        val handle = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(
            deps = deps,
            serviceAttemptSeq = 1L,
            cardCode = "50118826",
            fixedSsid = "FADHA.NET_41"
        )
        SilentLoginAttemptShadowBridge.onLoadingPortalWithDeps(deps, handle, 1L, "http://c.net/login")
        SilentLoginAttemptShadowBridge.onFormDetectedAndFilledWithDeps(deps, handle, 1L)

        // Attempt to jump straight from FORM_DETECTED -> SUCCESS without VERIFYING
        SilentLoginAttemptShadowBridge.onSuccessObservedWithDeps(
            deps = deps,
            handle = handle,
            currentServiceAttemptSeq = 1L,
            hasStatusPageDom = true
        )

        assertEquals(LoginAttemptState.FORM_DETECTED, deps.manager.currentAttempt.value?.state)
        assertTrue(
            deps.diagnosticStore.events.value.any {
                it.eventType == SilentLoginShadowEventType.SHADOW_SKIPPED
            }
        )
    }

    @Test
    fun `weak evidence success logs SUCCESS_OBSERVED_WITH_WEAK_EVIDENCE without inventing signals`() {
        val deps = newIsolatedDeps()
        val handle = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(
            deps = deps,
            serviceAttemptSeq = 1L,
            cardCode = "50118826",
            fixedSsid = "SPIDER. NET_47_4G"
        )
        SilentLoginAttemptShadowBridge.onLoadingPortalWithDeps(deps, handle, 1L, "http://c.net/login")
        SilentLoginAttemptShadowBridge.onFormDetectedAndFilledWithDeps(deps, handle, 1L)
        SilentLoginAttemptShadowBridge.onSubmittingWithDeps(deps, handle, 1L)
        SilentLoginAttemptShadowBridge.onVerifyingWithDeps(deps, handle, 1L)

        // All real evidence flags are false (e.g. URL shifted without DOM status/logout/balance/internet)
        SilentLoginAttemptShadowBridge.onSuccessObservedWithDeps(
            deps = deps,
            handle = handle,
            currentServiceAttemptSeq = 1L,
            portalUrlOrHost = "http://c.net/index.html",
            hasStatusPageDom = false,
            hasLogoutControl = false,
            hasBalanceData = false,
            isKnownSuccessUrl = false,
            internetCheckPassed = false
        )

        val snap = deps.diagnosticStore.snapshot.value
        assertEquals("SUCCESS_WITH_WEAK_EVIDENCE", snap.finalResult)
        assertTrue(snap.isWeakEvidenceSuccess)
        assertFalse(snap.verificationEvidences.contains(LoginVerificationEvidence.STATUS_PAGE_DOM.name))
        assertFalse(snap.verificationEvidences.contains(LoginVerificationEvidence.REAL_INTERNET_CONFIRMED.name))
        assertTrue(
            deps.diagnosticStore.events.value.any {
                it.eventType == SilentLoginShadowEventType.SUCCESS_OBSERVED_WITH_WEAK_EVIDENCE
            }
        )
        // Shadow attempt must not stay stuck active
        assertTrue(deps.manager.currentAttempt.value!!.isTerminal)
    }

    @Test
    fun `concurrent second attempt follows REJECT_NEW and ignores rejected callbacks cleanly`() {
        val deps = newIsolatedDeps()
        val first = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(
            deps = deps,
            serviceAttemptSeq = 1L,
            cardCode = "50118826",
            fixedSsid = "FADHA.NET_41"
        )
        SilentLoginAttemptShadowBridge.onLoadingPortalWithDeps(deps, first, 1L, "http://c.net/login")

        // Second start while first is still active -> REJECT_NEW
        val second = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(
            deps = deps,
            serviceAttemptSeq = 2L,
            cardCode = "99887766",
            fixedSsid = "SPIDER. NET_47_4G"
        )
        assertNull(second.shadowAttemptId)
        assertTrue(second.rejectedByPolicy)

        // First active attempt must NOT be cancelled or replaced
        val active = deps.manager.currentAttempt.value!!
        assertEquals(first.shadowAttemptId, active.attemptId)
        assertEquals(LoginAttemptState.LOADING_PORTAL, active.state)
        assertEquals("5011••26", active.maskedCardCode)

        // Subsequent transitions using the rejected handle must be ignored cleanly
        SilentLoginAttemptShadowBridge.onFormDetectedAndFilledWithDeps(deps, second, 2L)
        SilentLoginAttemptShadowBridge.onSubmittingWithDeps(deps, second, 2L)
        SilentLoginAttemptShadowBridge.onSuccessObservedWithDeps(deps, second, 2L, hasStatusPageDom = true)
        assertEquals(LoginAttemptState.LOADING_PORTAL, deps.manager.currentAttempt.value?.state)

        assertTrue(
            deps.diagnosticStore.events.value.any {
                it.eventType == SilentLoginShadowEventType.START_REJECTED_ACTIVE_ATTEMPT
            }
        )
        assertFalse(deps.diagnosticStore.exportSafeSummary().contains("99887766"))
    }

    @Test
    fun `new attempt succeeds cleanly once previous attempt reached terminal state`() {
        val deps = newIsolatedDeps()
        val first = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(deps, 1L, "50118826", "FADHA.NET_41")
        SilentLoginAttemptShadowBridge.onLoadingPortalWithDeps(deps, first, 1L)
        SilentLoginAttemptShadowBridge.onFailureObservedWithDeps(
            deps = deps,
            handle = first,
            currentServiceAttemptSeq = 1L,
            explicitReason = LoginFailureReason.TIMEOUT
        )
        assertEquals(LoginAttemptState.FAILURE, deps.manager.currentAttempt.value?.state)

        val second = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(deps, 2L, "67239994", "SPIDER. NET_47_4G")
        assertNotNull(second.shadowAttemptId)
        assertFalse(second.rejectedByPolicy)
        assertEquals(LoginAttemptState.PREPARING, deps.manager.currentAttempt.value?.state)
        assertEquals("SPIDER", deps.manager.currentAttempt.value?.providerKey)
    }

    @Test
    fun `double success late failure and onDestroy after success record TERMINAL_CALLBACK_IGNORED without overwriting SUCCESS`() {
        val deps = newIsolatedDeps()
        val handle = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(deps, 1L, "50118826", "FADHA.NET_41")
        SilentLoginAttemptShadowBridge.onLoadingPortalWithDeps(deps, handle, 1L)
        SilentLoginAttemptShadowBridge.onFormDetectedAndFilledWithDeps(deps, handle, 1L)
        SilentLoginAttemptShadowBridge.onSubmittingWithDeps(deps, handle, 1L)
        SilentLoginAttemptShadowBridge.onVerifyingWithDeps(deps, handle, 1L, movedAwayFromLogin = true)
        SilentLoginAttemptShadowBridge.onSuccessObservedWithDeps(
            deps = deps,
            handle = handle,
            currentServiceAttemptSeq = 1L,
            hasStatusPageDom = true,
            balanceText = "3 GB"
        )

        // Duplicate success + late error + onDestroy after SUCCESS
        SilentLoginAttemptShadowBridge.onSuccessObservedWithDeps(deps, handle, 1L, hasLogoutControl = true)
        SilentLoginAttemptShadowBridge.onFailureObservedWithDeps(deps, handle, 1L, LoginFailureReason.TIMEOUT, "timeout")
        SilentLoginAttemptShadowBridge.onCancelledObservedWithDeps(deps, handle, 1L, "service_destroyed")

        val attempt = deps.manager.currentAttempt.value!!
        assertEquals(LoginAttemptState.SUCCESS, attempt.state)
        assertTrue(attempt.result is LoginResult.Success)
        assertEquals("SUCCESS", deps.diagnosticStore.snapshot.value.finalResult)
        assertEquals(
            3,
            deps.diagnosticStore.events.value.count {
                it.eventType == SilentLoginShadowEventType.TERMINAL_CALLBACK_IGNORED
            }
        )
        assertFalse(
            deps.diagnosticStore.events.value.any {
                it.eventType == SilentLoginShadowEventType.CANCELLED_OBSERVED ||
                    it.eventType == SilentLoginShadowEventType.FAILURE_OBSERVED
            }
        )
    }

    @Test
    fun `late success after failure is ignored cleanly`() {
        val deps = newIsolatedDeps()
        val handle = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(deps, 1L, "50118826", "FADHA.NET_41")
        SilentLoginAttemptShadowBridge.onLoadingPortalWithDeps(deps, handle, 1L)
        SilentLoginAttemptShadowBridge.onFailureObservedWithDeps(
            deps = deps,
            handle = handle,
            currentServiceAttemptSeq = 1L,
            rawPortalMessage = "invalid username or password"
        )
        SilentLoginAttemptShadowBridge.onSuccessObservedWithDeps(deps, handle, 1L, hasStatusPageDom = true)

        assertEquals(LoginAttemptState.FAILURE, deps.manager.currentAttempt.value?.state)
        assertEquals(LoginFailureReason.INVALID_CARD, deps.manager.currentAttempt.value?.failureReason)
        assertTrue(
            deps.diagnosticStore.events.value.any {
                it.eventType == SilentLoginShadowEventType.TERMINAL_CALLBACK_IGNORED
            }
        )
    }

    @Test
    fun `stale callbacks from previous service attempt cannot mutate newer attempt`() {
        val deps = newIsolatedDeps()
        val first = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(deps, 1L, "50118826", "FADHA.NET_41")
        SilentLoginAttemptShadowBridge.onLoadingPortalWithDeps(deps, first, 1L)
        SilentLoginAttemptShadowBridge.onCancelledObservedWithDeps(deps, first, 1L, "superseded")

        val second = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(deps, 2L, "67239994", "SPIDER. NET_47_4G")
        SilentLoginAttemptShadowBridge.onLoadingPortalWithDeps(deps, second, 2L, "http://c.net/index.html")

        // Stale callbacks for seq 1 arrive while currentServiceAttemptSeq is 2
        SilentLoginAttemptShadowBridge.onFormDetectedAndFilledWithDeps(deps, first, currentServiceAttemptSeq = 2L)
        SilentLoginAttemptShadowBridge.onStaleCallbackObservedWithDeps(deps, first, "inject_js")
        SilentLoginAttemptShadowBridge.onFailureObservedWithDeps(deps, first, currentServiceAttemptSeq = 2L, LoginFailureReason.TIMEOUT)

        val current = deps.manager.currentAttempt.value!!
        assertEquals(second.shadowAttemptId, current.attemptId)
        assertEquals(LoginAttemptState.LOADING_PORTAL, current.state)
        assertEquals("SPIDER", current.providerKey)
        assertTrue(
            deps.diagnosticStore.events.value.count {
                it.eventType == SilentLoginShadowEventType.STALE_CALLBACK_REJECTED
            } >= 2
        )
    }

    @Test
    fun `classifies MikroTik and unknown portal errors accurately without forcing EXPIRED_CARD`() {
        val cases = listOf(
            "invalid voucher 50118826" to LoginFailureReason.INVALID_CARD,
            "انتهت صلاحية الكرت" to LoginFailureReason.EXPIRED_CARD,
            "انتهى الرصيد" to LoginFailureReason.NO_BALANCE,
            "uptime limit reached" to LoginFailureReason.TIME_EXHAUSTED,
            "no more sessions are allowed" to LoginFailureReason.ALREADY_IN_USE,
            "net::ERR_NAME_NOT_RESOLVED" to LoginFailureReason.PORTAL_UNREACHABLE,
            "unrecognized custom error text" to LoginFailureReason.UNKNOWN
        )

        for ((msg, expected) in cases) {
            val deps = newIsolatedDeps()
            val handle = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(deps, 1L, "50118826", "FADHA.NET_41")
            SilentLoginAttemptShadowBridge.onLoadingPortalWithDeps(deps, handle, 1L)
            SilentLoginAttemptShadowBridge.onFailureObservedWithDeps(
                deps = deps,
                handle = handle,
                currentServiceAttemptSeq = 1L,
                rawPortalMessage = msg,
                cardCodeToRedact = "50118826"
            )
            assertEquals("Mismatch for '$msg'", expected, deps.manager.currentAttempt.value?.failureReason)
        }
    }

    @Test
    fun `identity uses NetworkSessionRepository first and falls back to fixedSsid without portalHost or SettingsDataStore`() = runBlocking {
        app.settingsDataStore.saveLastBalanceInfo("1 GB", "2h", "POLLUTED_SETTINGS_NET", "11112222")

        // Case A: NetworkSessionRepository connected & valid
        app.networkSessionRepository.onWifiAvailable(
            networkHandle = 88L,
            ssid = "FADHA.NET_41 5G",
            isCaptive = true,
            portalUrl = "http://c.net/login"
        )
        val depsConnected = SilentLoginAttemptShadowBridge.ShadowDependencies(
            manager = app.loginAttemptManager,
            sessionRepository = app.networkSessionRepository,
            diagnosticStore = app.silentLoginShadowDiagnosticStore
        )
        val h1 = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(
            deps = depsConnected,
            serviceAttemptSeq = 1L,
            cardCode = "50118826",
            fixedSsid = "SPIDER. NET_47_4G",
            portalUrlOrHost = "http://c.net/login"
        )
        assertNotNull(h1.shadowAttemptId)
        assertEquals("FADHA", depsConnected.manager.currentAttempt.value?.providerKey)
        assertEquals("FADHA.NET_41 5G", depsConnected.manager.currentAttempt.value?.ssid)

        // Case B: NetworkSessionRepository disconnected -> uses fixedSsid via NetworkIdentityNormalizer (never SettingsDataStore or c.net)
        app.loginAttemptManager.reset()
        app.networkSessionRepository.onWifiLost(88L)
        val h2 = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(
            deps = depsConnected,
            serviceAttemptSeq = 2L,
            cardCode = "67239994",
            fixedSsid = "SPIDER. NET_47_4G",
            fixedProviderKey = "c.net",
            portalUrlOrHost = "http://c.net/index.html"
        )
        assertNotNull(h2.shadowAttemptId)
        assertEquals("SPIDER", depsConnected.manager.currentAttempt.value?.providerKey)
        assertEquals("SPIDER. NET_47_4G", depsConnected.manager.currentAttempt.value?.ssid)
    }

    @Test
    fun `exception inside diagnostic store or manager is contained without crashing`() {
        val failingPersistence = object : SilentLoginShadowDiagnosticStore.Persistence {
            override fun loadRawJson(): String? = null
            override fun saveRawJson(rawJson: String) = error("storage failure")
            override fun clear() = Unit
        }
        val throwingStore = SilentLoginShadowDiagnosticStore(persistence = failingPersistence)
        val deps = SilentLoginAttemptShadowBridge.ShadowDependencies(
            manager = LoginAttemptManager(),
            sessionRepository = NetworkSessionRepository(),
            diagnosticStore = throwingStore
        )

        val handle = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(
            deps = deps,
            serviceAttemptSeq = 1L,
            cardCode = "50118826",
            fixedSsid = "FADHA.NET_41"
        )
        assertNotNull(handle.shadowAttemptId)
        SilentLoginAttemptShadowBridge.onLoadingPortalWithDeps(deps, handle, 1L, "http://c.net/login")
        SilentLoginAttemptShadowBridge.onFailureObservedWithDeps(deps, handle, 1L, LoginFailureReason.TIMEOUT)
        assertEquals(LoginAttemptState.FAILURE, deps.manager.currentAttempt.value?.state)
    }

    @Test
    fun `needs user action and active cancel record expected shadow events`() {
        val deps = newIsolatedDeps()
        val handle = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(deps, 1L, "50118826", "FADHA.NET_41")
        SilentLoginAttemptShadowBridge.onLoadingPortalWithDeps(deps, handle, 1L)
        SilentLoginAttemptShadowBridge.onNeedsUserActionObservedWithDeps(
            deps = deps,
            handle = handle,
            currentServiceAttemptSeq = 1L,
            userMessage = "فتح المستخدم البوابة"
        )
        assertEquals(LoginAttemptState.NEEDS_USER_ACTION, deps.manager.currentAttempt.value?.state)

        SilentLoginAttemptShadowBridge.onCancelledObservedWithDeps(
            deps = deps,
            handle = handle,
            currentServiceAttemptSeq = 1L,
            cancelReason = "user_dismissed_pill"
        )
        assertEquals(LoginAttemptState.CANCELLED, deps.manager.currentAttempt.value?.state)
        val types = deps.diagnosticStore.events.value.map { it.eventType }
        assertTrue(types.contains(SilentLoginShadowEventType.NEEDS_USER_ACTION_OBSERVED))
        assertTrue(types.contains(SilentLoginShadowEventType.CANCELLED_OBSERVED))
    }

    @Test
    fun `robolectric SilentPortalLoginService records ATTEMPT_STARTED LOADING_PORTAL and CANCELLED_OBSERVED without crashing`() {
        app.networkSessionRepository.onWifiAvailable(
            networkHandle = 700L,
            ssid = "FADHA.NET_41",
            isCaptive = true,
            portalUrl = "http://c.net/login"
        )
        val controller = Robolectric.buildService(SilentPortalLoginService::class.java).create()
        val service = controller.get()

        val intent = Intent(app, SilentPortalLoginService::class.java).apply {
            putExtra(SilentPortalLoginService.EXTRA_CARD_CODE, "50118826")
            putExtra(SilentPortalLoginService.EXTRA_NETWORK_NAME, "FADHA.NET_41")
        }
        service.onStartCommand(intent, 0, 1)

        val active = app.loginAttemptManager.currentAttempt.value
        assertNotNull(active)
        assertEquals("FADHA", active!!.providerKey)
        assertEquals("5011••26", active.maskedCardCode)
        assertEquals(LoginAttemptState.LOADING_PORTAL, active.state)

        controller.destroy()

        val afterDestroy = app.loginAttemptManager.currentAttempt.value!!
        assertEquals(LoginAttemptState.CANCELLED, afterDestroy.state)
        val eventTypes = app.silentLoginShadowDiagnosticStore.events.value.map { it.eventType }
        assertTrue(eventTypes.contains(SilentLoginShadowEventType.ATTEMPT_STARTED))
        assertTrue(eventTypes.contains(SilentLoginShadowEventType.LOADING_PORTAL))
        assertTrue(eventTypes.contains(SilentLoginShadowEventType.CANCELLED_OBSERVED))
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun `diagnostics dialog third tab displays shadow snapshot warning and clears only login diagnostics`() {
        val now = System.currentTimeMillis()
        app.shadowDiagnosticStore.recordEvent(
            com.example.session.diagnostics.NetworkSessionShadowDiagnosticEvent(
                timestamp = now,
                eventType = com.example.session.diagnostics.ShadowDiagnosticEventType.AVAILABLE,
                shortSessionId = "s-net",
                networkHandle = 1L,
                ssid = "FADHA.NET_41",
                providerKey = "FADHA",
                isWifiConnected = true,
                isSsidMissing = false,
                isCaptive = true,
                isValidated = false,
                discoverySource = NetworkDiscoverySource.NETWORK_CALLBACK,
                sessionChanged = true
            )
        )
        val handle = SilentLoginAttemptShadowBridge.onAttemptStarted(
            context = app,
            serviceAttemptSeq = 1L,
            cardCode = "50118826",
            fixedSsid = "FADHA.NET_41",
            portalUrlOrHost = "http://c.net/login"
        )
        SilentLoginAttemptShadowBridge.onLoadingPortal(app, handle, 1L, "http://c.net/login")
        SilentLoginAttemptShadowBridge.onFormDetectedAndFilled(app, handle, 1L)
        SilentLoginAttemptShadowBridge.onSubmitting(app, handle, 1L)
        SilentLoginAttemptShadowBridge.onVerifying(app, handle, 1L, movedAwayFromLogin = true)
        SilentLoginAttemptShadowBridge.onSuccessObserved(
            context = app,
            handle = handle,
            currentServiceAttemptSeq = 1L,
            portalUrlOrHost = "http://c.net/status",
            hasStatusPageDom = true,
            hasLogoutControl = true,
            cardCodeToRedact = "50118826"
        )

        composeRule.setContent {
            KartiTheme {
                NetworkSessionDiagnosticsDialog(onDismiss = {})
            }
        }

        composeRule.onNodeWithTag("shadow_diag_tab_login_attempt").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("المصدر الرسمي لنتيجة الدخول الصامت: LoginAttemptManager (المعاينة لا تزال في Shadow Mode).").assertIsDisplayed()
        composeRule.onNodeWithTag("login_attempt_diag_snapshot_card").assertIsDisplayed()
        composeRule.onNodeWithText("Official Control").assertIsDisplayed()
        composeRule.onNodeWithText("يتحكم في الدخول").assertIsDisplayed()
        composeRule.onNodeWithText("FADHA.NET_41").assertIsDisplayed()
        composeRule.onNodeWithText("5011••26").assertExists()
        val exported = app.silentLoginShadowDiagnosticStore.exportSafeSummary()
        assertTrue(exported.contains("5011••26"))
        assertTrue(exported.contains("STATUS_PAGE_DOM"))
        assertFalse(exported.contains("50118826"))

        // Clear only login attempt diagnostics
        composeRule.onNodeWithTag("shadow_diag_clear_button").performClick()
        composeRule.waitForIdle()

        assertTrue(app.silentLoginShadowDiagnosticStore.events.value.isEmpty())
        assertEquals(1, app.shadowDiagnosticStore.events.value.size)
    }

    @Test
    fun `mac auto login verifies and succeeds without fabricating submitClicked`() {
        val deps = newIsolatedDeps()
        val handle = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(deps, 1L, "50118826", "FADHA.NET_41")
        SilentLoginAttemptShadowBridge.onLoadingPortalWithDeps(deps, handle, 1L, "http://c.net/status")
        SilentLoginAttemptShadowBridge.onVerifyingWithDeps(
            deps = deps,
            handle = handle,
            currentServiceAttemptSeq = 1L,
            movedAwayFromLogin = true,
            portalUrlOrHost = "http://c.net/status"
        )
        SilentLoginAttemptShadowBridge.onSuccessObservedWithDeps(
            deps = deps,
            handle = handle,
            currentServiceAttemptSeq = 1L,
            portalUrlOrHost = "http://c.net/status",
            hasLogoutControl = true,
            isKnownSuccessUrl = true
        )

        val attempt = deps.manager.currentAttempt.value!!
        assertEquals(LoginAttemptState.SUCCESS, attempt.state)
        assertFalse(attempt.formDetected)
        assertFalse(attempt.codeFilled)
        assertFalse(attempt.submitClicked)
        assertTrue(attempt.evidences.contains(LoginVerificationEvidence.LOGOUT_BUTTON_PRESENT))
    }

    @Test
    fun `explicit SUBMIT_BUTTON_NOT_FOUND and FORM_NOT_FOUND reasons are preserved`() {
        val deps1 = newIsolatedDeps()
        val h1 = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(deps1, 1L, "50118826", "FADHA.NET_41")
        SilentLoginAttemptShadowBridge.onLoadingPortalWithDeps(deps1, h1, 1L)
        SilentLoginAttemptShadowBridge.onFormDetectedAndFilledWithDeps(deps1, h1, 1L)
        SilentLoginAttemptShadowBridge.onFailureObservedWithDeps(
            deps = deps1,
            handle = h1,
            currentServiceAttemptSeq = 1L,
            explicitReason = LoginFailureReason.SUBMIT_BUTTON_NOT_FOUND,
            rawPortalMessage = "تم تعبئة الكود لكن تعذر الضغط على زر الدخول تلقائياً"
        )
        assertEquals(LoginFailureReason.SUBMIT_BUTTON_NOT_FOUND, deps1.manager.currentAttempt.value?.failureReason)
        assertTrue(deps1.manager.currentAttempt.value!!.codeFilled)
        assertFalse(deps1.manager.currentAttempt.value!!.submitClicked)

        val deps2 = newIsolatedDeps()
        val h2 = SilentLoginAttemptShadowBridge.onAttemptStartedWithDeps(deps2, 2L, "50118826", "FADHA.NET_41")
        SilentLoginAttemptShadowBridge.onLoadingPortalWithDeps(deps2, h2, 2L)
        SilentLoginAttemptShadowBridge.onFailureObservedWithDeps(
            deps = deps2,
            handle = h2,
            currentServiceAttemptSeq = 2L,
            explicitReason = LoginFailureReason.FORM_NOT_FOUND,
            rawPortalMessage = "لم يُعثر على حقل الكرت في البوابة — تم نسخ الكود (50118826)"
        )
        assertEquals(LoginFailureReason.FORM_NOT_FOUND, deps2.manager.currentAttempt.value?.failureReason)
        assertFalse(deps2.diagnosticStore.exportSafeSummary().contains("50118826"))
    }
}
