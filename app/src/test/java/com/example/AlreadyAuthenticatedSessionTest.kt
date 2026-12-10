package com.example

import android.app.Notification
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkInfo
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
import com.example.session.diagnostics.LastCardReadSource
import com.example.session.diagnostics.LastCardSaveRejectedReason
import com.example.session.diagnostics.SilentLoginShadowDiagnosticStore
import com.example.session.diagnostics.SilentLoginShadowEventType
import com.example.utils.WifiPortalHelper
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowNetworkInfo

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

    @Test
    fun `11 visible FADHA login page on c net login NEVER classifies ALREADY_AUTHENTICATED`() {
        val fadhaLoginJson = JSONObject().apply {
            put("hasLoginInput", true)
            put("hasLoginButton", true)
            put("hasLoginPrompt", true)
            put("hasVisibleLoginForm", true)
            put("hasLogoutButton", false)
            put("hasBalanceKeywords", false)
            put("hasErrorKeywords", false)
            put("url", "http://c.net/login")
        }

        val check = SilentPortalLoginService.evaluateAlreadyAuthenticatedState(
            wasActuallySubmitted = false,
            snap = fadhaLoginJson,
            bodySnippet = "ادخل رقم الكرت هنا تسجيل الدخول",
            fallbackPageUrl = "http://c.net/login"
        )
        assertFalse(check.isAlreadyAuthenticated)
        assertTrue(check.hasVisibleLoginForm)
        assertTrue(check.evidences.isEmpty())

        // Even if only visible login button + prompt are detected without input tag match, Priority 1 blocks ALREADY_AUTHENTICATED
        val buttonPromptOnlyJson = JSONObject().apply {
            put("hasLoginInput", false)
            put("hasLoginButton", true)
            put("hasLoginPrompt", true)
            put("hasVisibleLoginForm", true)
            put("hasLogoutButton", false)
            put("hasBalanceKeywords", false)
            put("url", "http://c.net/login")
        }
        val checkBtnPrompt = SilentPortalLoginService.evaluateAlreadyAuthenticatedState(
            wasActuallySubmitted = false,
            snap = buttonPromptOnlyJson,
            bodySnippet = "ادخل رقم الكرت هنا تسجيل الدخول",
            fallbackPageUrl = "http://c.net/login",
            realInternetConfirmed = true,
            isValidatedWifiSameNetwork = true
        )
        assertFalse(checkBtnPrompt.isAlreadyAuthenticated)
        assertTrue(checkBtnPrompt.hasVisibleLoginForm)

        val previewObs = PortalBrowserActivity.evaluatePreviewPortalObservation(
            pageUrl = "http://c.net/login",
            initialLoginUrl = "http://c.net/login",
            wasCodeSubmitted = false,
            inspectorJson = fadhaLoginJson,
            bodySnippet = "ادخل رقم الكرت هنا تسجيل الدخول",
            hasInternetCheckPassed = true,
            isValidatedWifiSameNetwork = true
        )
        assertFalse(previewObs.alreadyAuthenticated)
        assertFalse(previewObs.isConfirmedLoginSuccess)
    }

    @Test
    fun `12 priority 1 visible login form overrides internet probe validated wifi status URL and old balance`() {
        val conflictingJson = JSONObject().apply {
            put("hasLoginInput", true)
            put("hasLoginButton", true)
            put("hasVisibleLoginForm", true)
            put("hasLogoutButton", true)
            put("hasBalanceKeywords", true)
            put("remainingBalanceRaw", "500 MB")
            put("remainingTimeRaw", "2h")
            put("url", "http://c.net/status")
        }

        val silentCheck = SilentPortalLoginService.evaluateAlreadyAuthenticatedState(
            wasActuallySubmitted = false,
            snap = conflictingJson,
            bodySnippet = "ادخل رقم الكرت هنا الرصيد 500 MB تسجيل الدخول",
            fallbackPageUrl = "http://c.net/status",
            realInternetConfirmed = true,
            isValidatedWifiSameNetwork = true
        )
        assertFalse(silentCheck.isAlreadyAuthenticated)
        assertTrue(silentCheck.hasVisibleLoginForm)
        assertTrue(silentCheck.evidences.isEmpty())

        val previewObs = PortalBrowserActivity.evaluatePreviewPortalObservation(
            pageUrl = "http://c.net/status",
            initialLoginUrl = null,
            wasCodeSubmitted = false,
            inspectorJson = conflictingJson,
            bodySnippet = "ادخل رقم الكرت هنا تسجيل الدخول",
            hasInternetCheckPassed = true,
            isValidatedWifiSameNetwork = true
        )
        assertFalse(previewObs.alreadyAuthenticated)
        assertFalse(previewObs.isConfirmedLoginSuccess)
    }

    @Test
    fun `13 hidden login input on status page with visible logout classifies ALREADY_AUTHENTICATED`() {
        val hiddenLoginInputStatusJson = JSONObject().apply {
            put("hasLoginInput", false)
            put("hasLoginButton", false)
            put("hasLoginPrompt", false)
            put("hasVisibleLoginForm", false)
            put("hasLogoutButton", true)
            put("hasBalanceKeywords", false)
            put("hasErrorKeywords", false)
            put("url", "http://c.net/status")
        }

        val check = SilentPortalLoginService.evaluateAlreadyAuthenticatedState(
            wasActuallySubmitted = false,
            snap = hiddenLoginInputStatusJson,
            bodySnippet = "Status page — Logout",
            fallbackPageUrl = "http://c.net/status"
        )
        assertTrue(check.isAlreadyAuthenticated)
        assertFalse(check.hasVisibleLoginForm)
        assertTrue(check.hasStatusPage)
        assertTrue(check.hasLogoutControl)
        assertTrue(LoginVerificationEvidence.ALREADY_AUTHENTICATED_STATUS_PAGE in check.evidences)
        assertTrue(LoginVerificationEvidence.ALREADY_AUTHENTICATED_LOGOUT_CONTROL in check.evidences)
    }

    @Test
    fun `14 priority 2 explicit portal errors override internet probe and validated wifi flags`() {
        val phrases = listOf(
            "الكرت غير صحيح",
            "المستخدم غير موجود",
            "انتهى الرصيد",
            "انتهى الوقت",
            "فشل تسجيل الدخول"
        )
        for (phrase in phrases) {
            val errJson = JSONObject().apply {
                put("hasLoginInput", false)
                put("hasLogoutButton", false)
                put("hasErrorKeywords", true)
                put("errorMessage", phrase)
                put("url", "http://c.net/login")
            }
            val check = SilentPortalLoginService.evaluateAlreadyAuthenticatedState(
                wasActuallySubmitted = false,
                snap = errJson,
                bodySnippet = phrase,
                fallbackPageUrl = "http://c.net/login",
                realInternetConfirmed = true,
                isValidatedWifiSameNetwork = true
            )
            assertFalse("Phrase '$phrase' must NEVER yield ALREADY_AUTHENTICATED", check.isAlreadyAuthenticated)
            assertTrue("Phrase '$phrase' must flag blocking portal error", check.hasBlockingPortalError)
        }

        // Alert message also blocks ALREADY_AUTHENTICATED
        val alertJson = JSONObject().apply {
            put("hasLoginInput", false)
            put("hasLogoutButton", false)
            put("hasErrorKeywords", false)
            put("alertMessage", "Invalid voucher")
            put("url", "http://c.net/status")
        }
        val alertCheck = SilentPortalLoginService.evaluateAlreadyAuthenticatedState(
            wasActuallySubmitted = false,
            snap = alertJson,
            bodySnippet = "",
            fallbackPageUrl = "http://c.net/status",
            realInternetConfirmed = true,
            isValidatedWifiSameNetwork = true
        )
        assertFalse(alertCheck.isAlreadyAuthenticated)
        assertTrue(alertCheck.hasBlockingPortalError)
    }

    @Test
    fun `15 wifi internet check refuses cellular fallback and standalone probe never triggers ALREADY_AUTHENTICATED`() = runBlocking {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val shadowCm = Shadows.shadowOf(cm)

        // Register ONLY a cellular validated network (no Wi-Fi network matching active handle)
        val cellNetwork = ShadowNetwork.newInstance(901)
        val cellCaps = ShadowNetworkCapabilities.newInstance()
        Shadows.shadowOf(cellCaps).apply {
            addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }
        @Suppress("DEPRECATION")
        shadowCm.addNetwork(
            cellNetwork,
            ShadowNetworkInfo.newInstance(
                NetworkInfo.DetailedState.CONNECTED,
                ConnectivityManager.TYPE_MOBILE,
                0,
                true,
                true
            )
        )
        shadowCm.setNetworkCapabilities(cellNetwork, cellCaps)

        var fallbackProbeCalled = false
        val cellularOnlyResult = WifiPortalHelper.inspectWifiInternetAccess(
            context = app,
            expectedNetworkHandle = 501L,
            probeExecutor = { _, _ ->
                fallbackProbeCalled = true
                true
            }
        )
        assertFalse(fallbackProbeCalled)
        assertFalse(cellularOnlyResult.matchedExpectedHandle)
        assertFalse(cellularOnlyResult.probePassed)
        assertFalse(cellularOnlyResult.isValidatedSameWifi)
        assertFalse(WifiPortalHelper.checkRealInternetAccess(app, expectedNetworkHandle = 501L))

        // Standalone internet check on neutral DOM (no logout, no status, no balance, no validated Wi-Fi) must NOT pass
        val neutralJson = JSONObject().apply {
            put("hasLoginInput", false)
            put("hasLogoutButton", false)
            put("hasBalanceKeywords", false)
            put("hasErrorKeywords", false)
            put("url", "http://c.net/index.html")
        }
        val neutralCheck = SilentPortalLoginService.evaluateAlreadyAuthenticatedState(
            wasActuallySubmitted = false,
            snap = neutralJson,
            bodySnippet = "Welcome to hotspot",
            fallbackPageUrl = "http://c.net/index.html",
            realInternetConfirmed = true,
            isValidatedWifiSameNetwork = false
        )
        assertFalse(neutralCheck.isAlreadyAuthenticated)
        assertTrue(neutralCheck.evidences.isEmpty())
    }

    @Test
    fun `16 validated same wifi handle succeeds while jsError or null snapshot never classifies ALREADY_AUTHENTICATED`() = runBlocking {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val shadowCm = Shadows.shadowOf(cm)

        val wifiNetwork = ShadowNetwork.newInstance(777)
        val wifiHandle = wifiNetwork.networkHandle
        val wifiCaps = ShadowNetworkCapabilities.newInstance()
        Shadows.shadowOf(wifiCaps).apply {
            addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }
        @Suppress("DEPRECATION")
        shadowCm.addNetwork(
            wifiNetwork,
            ShadowNetworkInfo.newInstance(
                NetworkInfo.DetailedState.CONNECTED,
                ConnectivityManager.TYPE_WIFI,
                0,
                true,
                true
            )
        )
        shadowCm.setNetworkCapabilities(wifiNetwork, wifiCaps)

        // Wrong handle must be rejected even when validated Wi-Fi exists
        val mismatchResult = WifiPortalHelper.inspectWifiInternetAccess(
            context = app,
            expectedNetworkHandle = wifiHandle + 1L,
            probeExecutor = { _, _ -> true }
        )
        assertFalse(mismatchResult.matchedExpectedHandle)
        assertFalse(mismatchResult.isValidatedSameWifi)

        // Matching Wi-Fi handle with VALIDATED and !CAPTIVE_PORTAL succeeds cleanly
        val matchedResult = WifiPortalHelper.inspectWifiInternetAccess(
            context = app,
            expectedNetworkHandle = wifiHandle
        )
        assertTrue(matchedResult.matchedExpectedHandle)
        assertTrue(matchedResult.isValidatedSameWifi)
        assertTrue(matchedResult.probePassed)

        val silentCheck = SilentPortalLoginService.evaluateAlreadyAuthenticatedState(
            wasActuallySubmitted = false,
            snap = JSONObject().apply {
                put("hasLoginInput", false)
                put("hasLogoutButton", false)
                put("hasBalanceKeywords", false)
                put("hasErrorKeywords", false)
                put("url", "http://c.net/index.html")
            },
            bodySnippet = "",
            fallbackPageUrl = "http://c.net/index.html",
            realInternetConfirmed = matchedResult.probePassed,
            isValidatedWifiSameNetwork = matchedResult.isValidatedSameWifi
        )
        assertTrue(silentCheck.isAlreadyAuthenticated)
        assertTrue(LoginVerificationEvidence.ALREADY_AUTHENTICATED_NETWORK_VALIDATED in silentCheck.evidences)

        // JS Error / null snapshot must NEVER yield ALREADY_AUTHENTICATED even on /status or with internet flag
        val jsErrorCheck = SilentPortalLoginService.evaluateAlreadyAuthenticatedState(
            wasActuallySubmitted = false,
            snap = JSONObject().apply {
                put("jsError", true)
                put("url", "http://c.net/status")
            },
            fallbackPageUrl = "http://c.net/status",
            realInternetConfirmed = true,
            isValidatedWifiSameNetwork = true
        )
        assertFalse(jsErrorCheck.isAlreadyAuthenticated)
        assertTrue(jsErrorCheck.jsInspectorFailed)

        val previewNullObs = PortalBrowserActivity.evaluatePreviewPortalObservation(
            pageUrl = "http://c.net/status",
            initialLoginUrl = null,
            wasCodeSubmitted = false,
            inspectorJson = null,
            hasInternetCheckPassed = true,
            isValidatedWifiSameNetwork = true
        )
        assertFalse(previewNullObs.alreadyAuthenticated)
        assertFalse(previewNullObs.isConfirmedLoginSuccess)
    }

    @Test
    fun `17 saving last card immediately updates LastCardDiagnosticStore snapshot to SHARED_PREFERENCES and enabled`() {
        connectFadha("FADHA.NET_40", handle = 502L)
        val saveOutcome = LastCardByProviderStore.saveSuccessfulCardForAttempt(
            context = app,
            fixedSsid = "FADHA.NET_40",
            fixedProviderKey = "FADHA",
            cardCode = "4455667788",
            identitySource = LastCardIdentitySource.NETWORK_SESSION,
            portalUrlEvidence = "http://c.net/status"
        )
        assertTrue(saveOutcome.saved)

        val snap = LastCardDiagnosticStore.getInstance(app).snapshot.value
        assertTrue(snap.cardFound)
        assertEquals(LastCardReadSource.SHARED_PREFERENCES, snap.readSource)
        assertEquals("مفعّل", snap.buttonDisableReason)
        assertEquals("FADHA", snap.storageProviderKey)
        assertEquals("FADHA", snap.bubbleProviderKey)
        assertEquals("FADHA.NET_40", snap.bubbleSsid)
    }

    @Test
    fun `18 preview submission uses real UUID attemptId reaches SUCCESS and links BALANCE_EXTRACTED`() = runBlocking {
        connectFadha("FADHA.NET_40", handle = 505L)
        val code = "9911223344"

        val handle = SilentLoginAttemptShadowBridge.onPreviewAttemptSubmitted(
            context = app,
            previewAttemptSeq = 1L,
            cardCode = code,
            fixedSsid = "FADHA.NET_40",
            fixedProviderKey = "FADHA",
            portalUrlOrHost = "http://c.net/login"
        )
        assertNotNull(handle.shadowAttemptId)
        assertFalse(handle.rejectedByPolicy)
        assertFalse(handle.shadowAttemptId!!.startsWith("preview"))

        SilentLoginAttemptShadowBridge.onVerifying(
            context = app,
            handle = handle,
            currentServiceAttemptSeq = 1L,
            movedAwayFromLogin = true,
            portalUrlOrHost = "http://c.net/status"
        )
        SilentLoginAttemptShadowBridge.onSuccessObserved(
            context = app,
            handle = handle,
            currentServiceAttemptSeq = 1L,
            portalUrlOrHost = "http://c.net/status",
            balanceText = "750 ميجا",
            timeLeftText = "5 ساعة",
            hasStatusPageDom = true,
            hasLogoutControl = true,
            hasBalanceData = true,
            isKnownSuccessUrl = true,
            cardCodeToRedact = code
        )

        val extraction = PortalBrowserActivity.evaluatePreviewPortalObservation(
            pageUrl = "http://c.net/status",
            initialLoginUrl = "http://c.net/login",
            wasCodeSubmitted = true,
            inspectorJson = JSONObject().apply {
                put("hasLoginInput", false)
                put("hasLogoutButton", true)
                put("hasBalanceKeywords", true)
                put("hasErrorKeywords", false)
                put("remainingBalanceRaw", "750 MB")
                put("remainingTimeRaw", "5h")
                put("url", "http://c.net/status")
            }
        )
        assertTrue(extraction.isConfirmedLoginSuccess)

        val recorded = PortalBrowserActivity.handlePreviewConfirmedSuccessAndBalance(
            context = app,
            extractionResult = extraction,
            pageUrl = "http://c.net/status",
            cardCode = code,
            networkName = "FADHA.NET_40",
            providerKey = "FADHA",
            attemptSeq = 1,
            attemptIdOverride = handle.shadowAttemptId
        )
        assertTrue(recorded)

        val expectedShortId = SilentLoginShadowDiagnosticStore.shortenId(handle.shadowAttemptId!!)
        val snap = app.silentLoginShadowDiagnosticStore.snapshot.value
        assertEquals(LoginMode.PREVIEW.name, snap.loginMode)
        assertEquals(LoginAttemptState.SUCCESS.name, snap.state)
        assertEquals("SUCCESS", snap.finalResult)
        assertEquals(expectedShortId, snap.shortAttemptId)
        assertNotEquals("previe", snap.shortAttemptId)

        val balanceEvent = app.silentLoginShadowDiagnosticStore.events.value.lastOrNull()
        assertEquals(SilentLoginShadowEventType.BALANCE_EXTRACTED, balanceEvent?.eventType)
        assertEquals(expectedShortId, balanceEvent?.shortAttemptId)
        assertNotEquals("previe", balanceEvent?.shortAttemptId)
    }

    @Test
    fun `19 silent service onDestroy after ALREADY_AUTHENTICATED emits zero CANCELLED_OBSERVED or TERMINAL_CALLBACK_IGNORED`() {
        connectFadha("#__FADHAA.NET_16", handle = 710L)
        val controller = Robolectric.buildService(SilentPortalLoginService::class.java).create()
        val service = controller.get()

        val intent = Intent(app, SilentPortalLoginService::class.java).apply {
            putExtra(SilentPortalLoginService.EXTRA_CARD_CODE, "50118826")
            putExtra(SilentPortalLoginService.EXTRA_NETWORK_NAME, "#__FADHAA.NET_16")
        }
        service.onStartCommand(intent, 0, 1)

        val statusCheck = SilentPortalLoginService.evaluateAlreadyAuthenticatedState(
            wasActuallySubmitted = false,
            snap = JSONObject().apply {
                put("hasLoginInput", false)
                put("hasLogoutButton", true)
                put("hasBalanceKeywords", true)
                put("hasErrorKeywords", false)
                put("remainingBalanceRaw", "300 MB")
                put("url", "http://c.net/status")
            },
            bodySnippet = "Status: 300 MB",
            fallbackPageUrl = "http://c.net/status"
        )
        service.handleAlreadyAuthenticated(
            check = statusCheck,
            inspectorSucceeded = true
        )

        // Destroying service after reaching terminal state must NOT emit CANCELLED_OBSERVED or TERMINAL_CALLBACK_IGNORED
        controller.destroy()

        val eventTypes = app.silentLoginShadowDiagnosticStore.events.value.map { it.eventType }
        assertTrue(SilentLoginShadowEventType.ALREADY_AUTHENTICATED_DETECTED in eventTypes)
        assertFalse(SilentLoginShadowEventType.CANCELLED_OBSERVED in eventTypes)
        assertFalse(SilentLoginShadowEventType.TERMINAL_CALLBACK_IGNORED in eventTypes)
        assertEquals(
            LoginAttemptState.ALREADY_AUTHENTICATED,
            app.loginAttemptManager.currentAttempt.value?.state
        )
    }
}
