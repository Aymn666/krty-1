package com.example

import android.app.Notification
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.LastCardByProviderStore
import com.example.data.local.PortalSaveVerificationInput
import com.example.service.CardDispatchCoordinator
import com.example.service.NetworkSessionShadowBridge
import com.example.service.PortalSuccessNotificationHelper
import com.example.service.SilentLoginAttemptShadowBridge
import com.example.service.SilentPortalLoginService
import com.example.session.LoginAttemptManager
import com.example.session.LoginAttemptState
import com.example.session.LoginFailureReason
import com.example.session.LoginMode
import com.example.session.LoginVerificationEvidence
import com.example.session.diagnostics.LastCardDiagnosticEventType
import com.example.session.diagnostics.LastCardDiagnosticStore
import com.example.session.diagnostics.LastCardIdentitySource
import com.example.session.diagnostics.LastCardSaveRejectedReason
import com.example.session.diagnostics.SilentLoginShadowDiagnosticStore
import com.example.session.diagnostics.SilentLoginShadowEventType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AlreadyAuthenticatedSessionTest {

    private lateinit var app: KartiApplication

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences(LastCardByProviderStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        app.getSharedPreferences(LastCardDiagnosticStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        app.getSharedPreferences(SilentLoginShadowDiagnosticStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        LastCardByProviderStore.resetForTesting()
        PortalSuccessNotificationHelper.resetForTesting()
        LastCardDiagnosticStore.resetInstanceForTesting()
        app.loginAttemptManager.reset()
        app.silentLoginShadowDiagnosticStore.clear()
        app.networkSessionRepository.reset()
        CardDispatchCoordinator.clearPendingCode()
        CardDispatchCoordinator.clearSilentLoginState()
    }

    private fun connectFadha(ssid: String = "#__FADHAA.NET_16", handle: Long = 501L) {
        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = handle,
            rawSsid = ssid,
            rawBssid = "AA:BB:CC:11:22:33",
            isCaptive = true,
            isValidated = false
        )
    }

    @Test
    fun `01 portal opens status page before login form classifies ALREADY_AUTHENTICATED not FORM_NOT_FOUND`() {
        connectFadha("#__FADHAA.NET_16")
        val statusJson = JSONObject().apply {
            put("hasLoginInput", false)
            put("hasLogoutButton", true)
            put("hasBalanceKeywords", true)
            put("hasErrorKeywords", false)
            put("remainingBalanceRaw", "500 MB")
            put("remainingTimeRaw", "2h")
            put("url", "http://c.net/status")
        }

        val check = SilentPortalLoginService.evaluateAlreadyAuthenticatedState(
            wasActuallySubmitted = false,
            snap = statusJson,
            bodySnippet = "Status: Logged in. Remaining 500 MB",
            fallbackPageUrl = "http://c.net/status"
        )

        assertTrue(check.isAlreadyAuthenticated)
        assertTrue(check.hasStatusPage)
        assertTrue(check.hasLogoutControl)
        assertTrue(check.hasBalanceData)
        assertTrue(LoginVerificationEvidence.ALREADY_AUTHENTICATED_STATUS_PAGE in check.evidences)
        assertTrue(LoginVerificationEvidence.ALREADY_AUTHENTICATED_LOGOUT_CONTROL in check.evidences)
        assertTrue(LoginVerificationEvidence.ALREADY_AUTHENTICATED_BALANCE_FOUND in check.evidences)

        val handle = SilentLoginAttemptShadowBridge.onAttemptStarted(
            context = app,
            serviceAttemptSeq = 1L,
            cardCode = "8429105543",
            fixedSsid = "#__FADHAA.NET_16",
            fixedProviderKey = "FADHA",
            portalUrlOrHost = "http://c.net/status"
        )
        SilentLoginAttemptShadowBridge.onLoadingPortal(
            context = app,
            handle = handle,
            currentServiceAttemptSeq = 1L,
            portalUrlOrHost = "http://c.net/status"
        )
        SilentLoginAttemptShadowBridge.onAlreadyAuthenticatedObserved(
            context = app,
            handle = handle,
            currentServiceAttemptSeq = 1L,
            portalUrlOrHost = check.pageUrl,
            balanceText = check.balanceText,
            timeLeftText = check.timeLeftText,
            statusDetails = check.statusDetails,
            hasStatusPage = check.hasStatusPage,
            hasLogoutControl = check.hasLogoutControl,
            hasBalanceData = check.hasBalanceData,
            internetCheckPassed = check.internetCheckPassed,
            cardCodeToRedact = "8429105543"
        )

        val currentAttempt = app.loginAttemptManager.currentAttempt.value
        assertNotNull(currentAttempt)
        assertEquals(LoginAttemptState.ALREADY_AUTHENTICATED, currentAttempt?.state)
        assertNotEquals(LoginFailureReason.FORM_NOT_FOUND, currentAttempt?.failureReason)
        assertTrue(currentAttempt?.alreadyAuthenticated == true)
        assertFalse(currentAttempt?.submitClicked == true)
        assertFalse(currentAttempt?.shouldSaveLastCard == true)
    }

    @Test
    fun `02 logout and balance page on non-status URL without submit succeeds with submitClicked false`() {
        connectFadha("#__FADHAA.NET_16")
        val indexWithLogoutJson = JSONObject().apply {
            put("hasLoginInput", false)
            put("hasLogoutButton", true)
            put("hasBalanceKeywords", false)
            put("hasErrorKeywords", false)
            put("remainingBalanceRaw", "1.5 GB")
            put("remainingTimeRaw", "")
            put("url", "http://c.net/index.html")
        }

        val check = SilentPortalLoginService.evaluateAlreadyAuthenticatedState(
            wasActuallySubmitted = false,
            snap = indexWithLogoutJson,
            bodySnippet = "أنت متصل • تسجيل الخروج",
            fallbackPageUrl = "http://c.net/index.html"
        )

        assertTrue(check.isAlreadyAuthenticated)
        assertTrue(check.hasLogoutControl)
        assertTrue(check.hasBalanceData)

        val handle = SilentLoginAttemptShadowBridge.onAttemptStarted(
            context = app,
            serviceAttemptSeq = 2L,
            cardCode = "5544332211",
            fixedSsid = "#__FADHAA.NET_16",
            fixedProviderKey = "FADHA",
            portalUrlOrHost = "http://c.net/index.html"
        )
        SilentLoginAttemptShadowBridge.onLoadingPortal(
            context = app,
            handle = handle,
            currentServiceAttemptSeq = 2L,
            portalUrlOrHost = "http://c.net/index.html"
        )
        SilentLoginAttemptShadowBridge.onAlreadyAuthenticatedObserved(
            context = app,
            handle = handle,
            currentServiceAttemptSeq = 2L,
            portalUrlOrHost = "http://c.net/index.html",
            balanceText = check.balanceText,
            timeLeftText = check.timeLeftText,
            hasStatusPage = check.hasStatusPage,
            hasLogoutControl = check.hasLogoutControl,
            hasBalanceData = check.hasBalanceData,
            cardCodeToRedact = "5544332211"
        )

        val snap = app.silentLoginShadowDiagnosticStore.snapshot.value
        assertEquals(LoginAttemptState.ALREADY_AUTHENTICATED.name, snap.state)
        assertTrue(snap.alreadyAuthenticated)
        assertFalse(snap.submitClicked)
        assertFalse(snap.shouldSaveLastCard)
        assertEquals(LoginAttemptManager.ALREADY_AUTHENTICATED_REASON_AR, snap.reason)

        val notif = PortalSuccessNotificationHelper.buildSuccessNotification(
            context = app,
            title = "✅ أنت مسجل دخول بالفعل على هذه الشبكة",
            balanceText = check.balanceText,
            timeLeftText = check.timeLeftText,
            networkName = "#__FADHAA.NET_16",
            cardCode = "",
            alreadyAuthenticated = true
        )
        val notifTitle = notif.extras.getString(Notification.EXTRA_TITLE).orEmpty()
        assertTrue(notifTitle.contains("أنت مسجل دخول بالفعل"))
    }

    @Test
    fun `03 scanned card not submitted emits skip diagnostic and never saves Last Card`() {
        connectFadha("#__FADHAA.NET_16")
        val scannedCode = "8429105543"

        LastCardDiagnosticStore.getInstance(app).recordSaveSkippedAlreadyAuthenticatedNoSubmit(
            ssid = "#__FADHAA.NET_16",
            providerKey = "FADHA",
            identitySource = LastCardIdentitySource.NETWORK_SESSION,
            storedKey = LastCardByProviderStore.codeKey("FADHA"),
            maskedCode = LastCardByProviderStore.maskCardCode(scannedCode),
            networkSessionProviderKey = "FADHA",
            portalHostEvidence = "c.net"
        )

        val handle = SilentLoginAttemptShadowBridge.onAttemptStarted(
            context = app,
            serviceAttemptSeq = 3L,
            cardCode = scannedCode,
            fixedSsid = "#__FADHAA.NET_16",
            fixedProviderKey = "FADHA",
            portalUrlOrHost = "http://c.net/status"
        )
        SilentLoginAttemptShadowBridge.onLoadingPortal(
            context = app,
            handle = handle,
            currentServiceAttemptSeq = 3L,
            portalUrlOrHost = "http://c.net/status"
        )
        SilentLoginAttemptShadowBridge.onAlreadyAuthenticatedObserved(
            context = app,
            handle = handle,
            currentServiceAttemptSeq = 3L,
            portalUrlOrHost = "http://c.net/status",
            hasStatusPage = true,
            hasLogoutControl = true,
            cardCodeToRedact = scannedCode
        )

        assertEquals(null, LastCardByProviderStore.getLastCardByProvider(app, "FADHA"))

        val lastCardEvents = LastCardDiagnosticStore.getInstance(app).events.value
        assertFalse(lastCardEvents.any { it.eventType == LastCardDiagnosticEventType.LAST_CARD_SAVE_SUCCESS })
        val skipEvent = lastCardEvents.lastOrNull {
            it.eventType == LastCardDiagnosticEventType.LAST_CARD_SAVE_SKIPPED_ALREADY_AUTHENTICATED_NO_SUBMIT
        }
        assertNotNull(skipEvent)
        assertEquals(
            LastCardDiagnosticEventType.LAST_CARD_SAVE_SKIPPED_ALREADY_AUTHENTICATED_NO_SUBMIT,
            skipEvent?.eventType
        )
        assertEquals(LastCardSaveRejectedReason.ALREADY_AUTHENTICATED_WITHOUT_SUBMIT, skipEvent?.rejectedReason)
        assertEquals(
            LastCardByProviderStore.SKIP_REASON_ALREADY_AUTHENTICATED_NO_SUBMIT,
            skipEvent?.reason
        )

        val shadowEvents = app.silentLoginShadowDiagnosticStore.events.value.map { it.eventType }
        assertTrue(SilentLoginShadowEventType.ALREADY_AUTHENTICATED_DETECTED in shadowEvents)
        assertTrue(SilentLoginShadowEventType.CARD_NOT_SUBMITTED in shadowEvents)
        assertTrue(
            SilentLoginShadowEventType.LAST_CARD_SAVE_SKIPPED_ALREADY_AUTHENTICATED_NO_SUBMIT in shadowEvents
        )

        val report = app.silentLoginShadowDiagnosticStore.exportSafeSummary()
        assertTrue(report.contains("Already authenticated=نعم"))
        assertTrue(report.contains("Card submitted=لا"))
        assertTrue(report.contains("Should save last card=لا"))
        assertTrue(report.contains("Reason=${LoginAttemptManager.ALREADY_AUTHENTICATED_REASON_AR}"))
    }

    @Test
    fun `04 existing last card for FADHA is preserved without overwrite or deletion on roam`() {
        connectFadha("FADHA.NET_40", handle = 502L)
        val originalCard = "1122334455"
        val saveOutcome = LastCardByProviderStore.saveSuccessfulCardForAttempt(
            context = app,
            fixedSsid = "FADHA.NET_40",
            fixedProviderKey = "FADHA",
            cardCode = originalCard,
            identitySource = LastCardIdentitySource.NETWORK_SESSION,
            portalUrlEvidence = "http://c.net/status"
        )
        assertTrue(saveOutcome.saved)
        assertEquals(originalCard, LastCardByProviderStore.getLastCardByProvider(app, "FADHA")?.code)

        // User roams to another FADHA AP; portal opens directly already authenticated while user holds a newer scanned card
        connectFadha("#__FADHAA.NET_16", handle = 503L)
        val newScannedCard = "9988776655"

        val statusNoSubmitDecision = LastCardByProviderStore.evaluatePortalLoginSuccessForSave(
            PortalSaveVerificationInput(
                wasActuallySubmitted = false,
                pageUrl = "http://c.net/status",
                hasLoginInput = false,
                hasLogoutControl = true,
                balanceText = "200 ميجا"
            )
        )
        assertFalse(statusNoSubmitDecision.shouldSave)
        assertEquals(LastCardSaveRejectedReason.NO_SUCCESS_EVIDENCE, statusNoSubmitDecision.rejectedReason)
        assertEquals("not_actually_submitted", statusNoSubmitDecision.reasonMessage)

        val previewObservation = PortalBrowserActivity.evaluatePreviewPortalObservation(
            pageUrl = "http://c.net/status",
            initialLoginUrl = null,
            wasCodeSubmitted = false,
            inspectorJson = JSONObject().apply {
                put("hasLoginInput", false)
                put("hasLogoutButton", true)
                put("hasBalanceKeywords", true)
                put("hasErrorKeywords", false)
                put("remainingBalanceRaw", "200 MB")
                put("url", "http://c.net/status")
            }
        )
        assertTrue(previewObservation.alreadyAuthenticated)

        runBlocking {
            PortalBrowserActivity.handlePreviewAlreadyAuthenticatedObserved(
                context = app,
                extractionResult = previewObservation,
                pageUrl = "http://c.net/status",
                unsubmittedCardCode = newScannedCard,
                networkName = "#__FADHAA.NET_16"
            )
        }

        val preserved = LastCardByProviderStore.getLastCardByProvider(app, "FADHA")
        assertNotNull(preserved)
        assertEquals(originalCard, preserved?.code)
        assertEquals("FADHA.NET_40", preserved?.ssid)
    }

    @Test
    fun `05 balance extracted on already authenticated session updates SettingsDataStore and diagnostics`() = runBlocking {
        connectFadha("#__FADHAA.NET_16")
        val observation = PortalBrowserActivity.evaluatePreviewPortalObservation(
            pageUrl = "http://c.net/status",
            initialLoginUrl = null,
            wasCodeSubmitted = false,
            inspectorJson = JSONObject().apply {
                put("hasLoginInput", false)
                put("hasLogoutButton", true)
                put("hasBalanceKeywords", true)
                put("hasErrorKeywords", false)
                put("remainingBalanceRaw", "250 MB")
                put("remainingTimeRaw", "3h")
                put("url", "http://c.net/status")
            }
        )

        assertTrue(observation.alreadyAuthenticated)
        assertTrue(observation.hasBalanceData)
        assertTrue(observation.balanceText.contains("250"))

        handleAlreadyAuthAndVerifyBalance(observation, "8429105543")
    }

    private suspend fun handleAlreadyAuthAndVerifyBalance(
        observation: PortalBrowserActivity.PreviewBalanceExtractionResult,
        unsubmittedCode: String
    ) {
        var postedCount = 0
        PortalBrowserActivity.handlePreviewAlreadyAuthenticatedObserved(
            context = app,
            extractionResult = observation,
            pageUrl = "http://c.net/status",
            unsubmittedCardCode = unsubmittedCode,
            networkName = "#__FADHAA.NET_16",
            notificationPoster = { _, _, _ -> postedCount++ }
        )
        assertEquals(1, postedCount)

        val settings = app.settingsDataStore.settingsFlow.first()
        assertEquals(observation.balanceText, settings.lastBalanceText)
        assertEquals(observation.timeLeftText, settings.lastTimeLeftText)
        assertEquals("#__FADHAA.NET_16", settings.lastBalanceNetwork)
        assertEquals("", settings.lastBalanceCode)

        val lastEvent = app.silentLoginShadowDiagnosticStore.events.value.lastOrNull()
        assertEquals(SilentLoginShadowEventType.BALANCE_EXTRACTED, lastEvent?.eventType)
        assertTrue(lastEvent?.alreadyAuthenticated == true)
        assertFalse(lastEvent?.shouldSaveLastCard == true)
    }

    @Test
    fun `06 missing form without status logout balance or internet remains FORM_NOT_FOUND`() {
        val emptyPageJson = JSONObject().apply {
            put("hasLoginInput", false)
            put("hasLogoutButton", false)
            put("hasBalanceKeywords", false)
            put("hasErrorKeywords", false)
            put("remainingBalanceRaw", "")
            put("remainingTimeRaw", "")
            put("statusDetails", "")
            put("url", "http://c.net/other.html")
        }

        val check = SilentPortalLoginService.evaluateAlreadyAuthenticatedState(
            wasActuallySubmitted = false,
            snap = emptyPageJson,
            bodySnippet = "Loading page please wait",
            fallbackPageUrl = "http://c.net/other.html",
            realInternetConfirmed = false
        )

        assertFalse(check.isAlreadyAuthenticated)
        assertTrue(check.evidences.isEmpty())

        // Also test portal rejection error text prevents false already-authenticated classification
        val rejectedJson = JSONObject().apply {
            put("hasLoginInput", false)
            put("hasLogoutButton", false)
            put("hasBalanceKeywords", false)
            put("hasErrorKeywords", true)
            put("errorMessage", "الكرت غير صحيح أو منتهي")
            put("url", "http://c.net/status")
        }
        val rejectedCheck = SilentPortalLoginService.evaluateAlreadyAuthenticatedState(
            wasActuallySubmitted = false,
            snap = rejectedJson,
            bodySnippet = "الكرت غير صحيح أو منتهي",
            fallbackPageUrl = "http://c.net/status",
            realInternetConfirmed = false
        )
        assertFalse(rejectedCheck.isAlreadyAuthenticated)
        assertTrue(rejectedCheck.hasBlockingPortalError)
    }

    @Test
    fun `07 submitting card then reaching status DOES save Last Card and sets Card submitted true`() {
        connectFadha("#__FADHAA.NET_16")
        val realCode = "7744112299"

        val handle = SilentLoginAttemptShadowBridge.onAttemptStarted(
            context = app,
            serviceAttemptSeq = 7L,
            cardCode = realCode,
            fixedSsid = "#__FADHAA.NET_16",
            fixedProviderKey = "FADHA",
            portalUrlOrHost = "http://c.net/login"
        )
        SilentLoginAttemptShadowBridge.onLoadingPortal(app, handle, 7L, "http://c.net/login")
        SilentLoginAttemptShadowBridge.onFormDetectedAndFilled(app, handle, 7L, true, true, "http://c.net/login")
        SilentLoginAttemptShadowBridge.onSubmitting(app, handle, 7L, "http://c.net/login")
        SilentLoginAttemptShadowBridge.onVerifying(app, handle, 7L, movedAwayFromLogin = true, portalUrlOrHost = "http://c.net/status")
        SilentLoginAttemptShadowBridge.onSuccessObserved(
            context = app,
            handle = handle,
            currentServiceAttemptSeq = 7L,
            portalUrlOrHost = "http://c.net/status",
            balanceText = "300 ميجا",
            hasStatusPageDom = true,
            hasLogoutControl = true,
            hasBalanceData = true,
            isKnownSuccessUrl = true,
            cardCodeToRedact = realCode
        )

        val saveOutcome = PortalBrowserActivity.saveVerifiedSubmissionLastCard(
            context = app,
            wasActuallySubmitted = true,
            isConfirmedStatusPage = true,
            hasPortalError = false,
            submittedCardCode = realCode,
            submittedNetworkName = "#__FADHAA.NET_16",
            submittedProviderKey = "FADHA",
            submittedIdentitySource = LastCardIdentitySource.NETWORK_SESSION,
            pageUrl = "http://c.net/status",
            attemptId = "browser_7",
            explicitVerificationInput = PortalSaveVerificationInput(
                wasActuallySubmitted = true,
                pageUrl = "http://c.net/status",
                hasLoginInput = false,
                hasLogoutControl = true,
                balanceText = "300 ميجا",
                isKnownSuccessUrl = true
            )
        )

        assertTrue(saveOutcome?.saved == true)
        assertEquals(realCode, LastCardByProviderStore.getLastCardByProvider(app, "FADHA")?.code)

        val report = app.silentLoginShadowDiagnosticStore.exportSafeSummary()
        assertTrue(report.contains("Final result=SUCCESS"))
        assertTrue(report.contains("Already authenticated=لا"))
        assertTrue(report.contains("Card submitted=نعم"))
        assertTrue(report.contains("Should save last card=نعم"))
    }

    @Test
    fun `08 preview opening status directly records PREVIEW and ALREADY_AUTHENTICATED instead of IDLE`() = runBlocking {
        connectFadha("#__FADHAA.NET_16")
        val statusJson = JSONObject().apply {
            put("hasLoginInput", false)
            put("hasLogoutButton", true)
            put("hasBalanceKeywords", true)
            put("hasErrorKeywords", false)
            put("remainingBalanceRaw", "420 MB")
            put("remainingTimeRaw", "4h")
            put("url", "http://c.net/status")
        }

        val observation = PortalBrowserActivity.evaluatePreviewPortalObservation(
            pageUrl = "http://c.net/status",
            initialLoginUrl = null,
            wasCodeSubmitted = false,
            inspectorJson = statusJson
        )
        assertTrue(observation.isConfirmedLoginSuccess)
        assertTrue(observation.alreadyAuthenticated)

        val banner = PortalBrowserActivity.buildPreviewBalanceBannerText(
            balanceText = observation.balanceText,
            timeLeftText = observation.timeLeftText,
            alreadyAuthenticated = true
        )
        assertNotNull(banner)
        assertTrue(banner!!.contains("الجلسة نشطة"))

        val recordedId = PortalBrowserActivity.handlePreviewAlreadyAuthenticatedObserved(
            context = app,
            extractionResult = observation,
            pageUrl = "http://c.net/status",
            unsubmittedCardCode = null,
            networkName = "#__FADHAA.NET_16"
        )
        assertNotNull(recordedId)

        val attempt = app.loginAttemptManager.currentAttempt.value
        assertNotNull(attempt)
        assertEquals(LoginMode.PREVIEW, attempt?.mode)
        assertEquals(LoginAttemptState.ALREADY_AUTHENTICATED, attempt?.state)
        assertFalse(attempt?.submitClicked == true)
        assertTrue(attempt?.alreadyAuthenticated == true)
        assertFalse(attempt?.shouldSaveLastCard == true)

        val snap = app.silentLoginShadowDiagnosticStore.snapshot.value
        assertEquals(LoginMode.PREVIEW.name, snap.loginMode)
        assertEquals(LoginAttemptState.ALREADY_AUTHENTICATED.name, snap.state)
        assertNotEquals(LoginAttemptState.IDLE.name, snap.state)
        assertTrue(snap.alreadyAuthenticated)
        assertFalse(snap.submitClicked)
        assertFalse(snap.shouldSaveLastCard)
    }

    @Test
    fun `09 full scanned card code never appears in any diagnostic export during already authenticated`() = runBlocking {
        connectFadha("#__FADHAA.NET_16")
        val secretCode = "8429105543"

        val handle = SilentLoginAttemptShadowBridge.onAttemptStarted(
            context = app,
            serviceAttemptSeq = 9L,
            cardCode = secretCode,
            fixedSsid = "#__FADHAA.NET_16",
            fixedProviderKey = "FADHA",
            portalUrlOrHost = "http://c.net/status?card=$secretCode"
        )
        SilentLoginAttemptShadowBridge.onLoadingPortal(app, handle, 9L, "http://c.net/status")
        SilentLoginAttemptShadowBridge.onAlreadyAuthenticatedObserved(
            context = app,
            handle = handle,
            currentServiceAttemptSeq = 9L,
            portalUrlOrHost = "http://c.net/status?card=$secretCode",
            balanceText = "250 ميجا $secretCode",
            hasStatusPage = true,
            hasLogoutControl = true,
            hasBalanceData = true,
            cardCodeToRedact = secretCode
        )
        LastCardDiagnosticStore.getInstance(app).recordSaveSkippedAlreadyAuthenticatedNoSubmit(
            ssid = "#__FADHAA.NET_16",
            providerKey = "FADHA",
            identitySource = LastCardIdentitySource.NETWORK_SESSION,
            storedKey = LastCardByProviderStore.codeKey("FADHA"),
            maskedCode = LastCardByProviderStore.maskCardCode(secretCode),
            portalHostEvidence = "http://c.net/status?code=$secretCode"
        )

        val shadowReport = app.silentLoginShadowDiagnosticStore.exportSafeSummary()
        val lastCardReport = LastCardDiagnosticStore.getInstance(app).exportSafeSummary()
        val loginDiagSummary = app.loginAttemptManager.diagnosticStore.exportSafeSummary()

        assertFalse(shadowReport.contains(secretCode))
        assertFalse(lastCardReport.contains(secretCode))
        assertFalse(loginDiagSummary.contains(secretCode))
    }

    @Test
    fun `10 portalHost c net is never used as providerKey during already authenticated session`() = runBlocking {
        // Connect on SPIDER using c.net portal; FADHA previously saved a card
        connectFadha("FADHA.NET_40", handle = 601L)
        LastCardByProviderStore.saveSuccessfulCardForAttempt(
            context = app,
            fixedSsid = "FADHA.NET_40",
            fixedProviderKey = "FADHA",
            cardCode = "1122334455",
            identitySource = LastCardIdentitySource.NETWORK_SESSION,
            portalUrlEvidence = "http://c.net/login"
        )

        connectFadha("SPIDER. NET_47_5G", handle = 602L)
        val previewObs = PortalBrowserActivity.evaluatePreviewPortalObservation(
            pageUrl = "http://c.net/index.html",
            initialLoginUrl = null,
            wasCodeSubmitted = false,
            inspectorJson = JSONObject().apply {
                put("hasLoginInput", false)
                put("hasLogoutButton", true)
                put("hasBalanceKeywords", true)
                put("hasErrorKeywords", false)
                put("remainingBalanceRaw", "100 MB")
                put("url", "http://c.net/index.html")
            }
        )
        assertTrue(previewObs.alreadyAuthenticated)

        PortalBrowserActivity.handlePreviewAlreadyAuthenticatedObserved(
            context = app,
            extractionResult = previewObs,
            pageUrl = "http://c.net/index.html",
            unsubmittedCardCode = "6655443322",
            networkName = "SPIDER. NET_47_5G"
        )

        val snap = app.silentLoginShadowDiagnosticStore.snapshot.value
        assertEquals("SPIDER", snap.providerKey)
        assertEquals("c.net", snap.portalHost)
        assertNotEquals("c.net", snap.providerKey)
        assertNotEquals("C.NET", snap.providerKey)

        // FADHA remains untouched and SPIDER has no falsely saved card
        assertEquals("1122334455", LastCardByProviderStore.getLastCardByProvider(app, "FADHA")?.code)
        assertEquals(null, LastCardByProviderStore.getLastCardByProvider(app, "SPIDER"))
    }
}
