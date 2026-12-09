package com.example

import android.app.Notification
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.LastCardByProviderStore
import com.example.service.CardDispatchCoordinator
import com.example.service.NetworkSessionShadowBridge
import com.example.service.PortalSuccessNotificationHelper
import com.example.service.SilentLoginState
import com.example.session.LoginMode
import com.example.session.diagnostics.LastCardDiagnosticStore
import com.example.session.diagnostics.LastCardIdentitySource
import com.example.session.diagnostics.SilentLoginShadowDiagnosticStore
import com.example.session.diagnostics.SilentLoginShadowEventType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PortalBrowserActivityBalanceTest {

    private lateinit var app: KartiApplication

    @Before
    fun setUp() = runBlocking {
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences(LastCardByProviderStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        app.getSharedPreferences(LastCardDiagnosticStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        LastCardByProviderStore.resetForTesting()
        PortalSuccessNotificationHelper.resetForTesting()
        LastCardDiagnosticStore.resetInstanceForTesting()
        app.silentLoginShadowDiagnosticStore.clear()
        app.networkSessionRepository.reset()
        CardDispatchCoordinator.clearPendingCode()
        CardDispatchCoordinator.clearSilentLoginState()
    }

    @Test
    fun `01 preview never extracts balance before confirmed login success`() = runBlocking {
        val preLoginJson = JSONObject().apply {
            put("hasLoginInput", true)
            put("hasLogoutButton", false)
            put("hasBalanceKeywords", true)
            put("hasErrorKeywords", false)
            put("remainingBalanceRaw", "250 MB")
            put("remainingTimeRaw", "2h")
            put("url", "http://c.net/login")
        }

        val observation = PortalBrowserActivity.evaluatePreviewPortalObservation(
            pageUrl = "http://c.net/login",
            initialLoginUrl = "http://c.net/login",
            wasCodeSubmitted = true,
            inspectorJson = preLoginJson
        )

        assertFalse(observation.isConfirmedLoginSuccess)
        assertFalse(observation.hasBalanceData)
        assertEquals("", observation.balanceText)

        val handled = PortalBrowserActivity.handlePreviewConfirmedSuccessAndBalance(
            context = app,
            extractionResult = observation,
            pageUrl = "http://c.net/login",
            cardCode = "5011367226",
            networkName = "FADHA.NET_41 5G",
            attemptSeq = 1
        )
        assertFalse(handled)
        assertFalse(
            app.silentLoginShadowDiagnosticStore.events.value.any {
                it.eventType == SilentLoginShadowEventType.BALANCE_EXTRACTED
            }
        )
    }

    @Test
    fun `02 balance extraction failure in preview does not cancel Last Card save when login is confirmed`() = runBlocking {
        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 201L,
            rawSsid = "FADHA.NET_41 5G",
            rawBssid = "AA:BB:CC:11:22:33",
            isCaptive = true,
            isValidated = false
        )

        val statusNoBalanceJson = JSONObject().apply {
            put("hasLoginInput", false)
            put("hasLogoutButton", true)
            put("hasBalanceKeywords", false)
            put("hasErrorKeywords", false)
            put("remainingBalanceRaw", "")
            put("remainingTimeRaw", "")
            put("url", "http://c.net/status")
        }

        val observation = PortalBrowserActivity.evaluatePreviewPortalObservation(
            pageUrl = "http://c.net/status",
            initialLoginUrl = "http://c.net/login",
            wasCodeSubmitted = true,
            inspectorJson = statusNoBalanceJson
        )

        assertTrue(observation.isConfirmedLoginSuccess)
        assertTrue(observation.lastCardDecision.shouldSave)
        assertFalse(observation.hasBalanceData)

        val saveOutcome = PortalBrowserActivity.saveVerifiedSubmissionLastCard(
            context = app,
            wasActuallySubmitted = true,
            isConfirmedStatusPage = observation.lastCardDecision.shouldSave,
            hasPortalError = false,
            submittedCardCode = "5011367226",
            submittedNetworkName = "FADHA.NET_41 5G",
            submittedProviderKey = "FADHA",
            submittedIdentitySource = LastCardIdentitySource.NETWORK_SESSION,
            pageUrl = "http://c.net/status",
            attemptId = "browser_2",
            successEvidence = observation.lastCardDecision.evidence
        )

        assertNotNull(saveOutcome)
        assertTrue(saveOutcome!!.saved)
        assertEquals("5011367226", LastCardByProviderStore.getLastCardByProvider(app, "FADHA")?.code)

        var postedCount = 0
        PortalBrowserActivity.handlePreviewConfirmedSuccessAndBalance(
            context = app,
            extractionResult = observation,
            pageUrl = "http://c.net/status",
            cardCode = "5011367226",
            networkName = "FADHA.NET_41 5G",
            attemptSeq = 2,
            notificationPoster = { _, _, _ -> postedCount++ }
        )
        assertEquals(0, postedCount)
    }

    @Test
    fun `03 empty or unparseable balance records BALANCE_NOT_AVAILABLE and never posts fake balance notification`() = runBlocking {
        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 202L,
            rawSsid = "FADHA.NET_41 5G",
            rawBssid = "AA:BB:CC:11:22:33",
            isCaptive = true,
            isValidated = false
        )

        // Case A: page lacks balance fields
        val lackFieldsObservation = PortalBrowserActivity.evaluatePreviewPortalObservation(
            pageUrl = "http://c.net/status",
            initialLoginUrl = "http://c.net/login",
            wasCodeSubmitted = true,
            inspectorJson = JSONObject().apply {
                put("hasLoginInput", false)
                put("hasLogoutButton", true)
                put("hasBalanceKeywords", false)
                put("hasErrorKeywords", false)
                put("remainingBalanceRaw", "")
                put("remainingTimeRaw", "")
                put("url", "http://c.net/status")
            }
        )
        assertTrue(lackFieldsObservation.isConfirmedLoginSuccess)
        assertFalse(lackFieldsObservation.hasBalanceData)

        var postedCount = 0
        PortalBrowserActivity.handlePreviewConfirmedSuccessAndBalance(
            context = app,
            extractionResult = lackFieldsObservation,
            pageUrl = "http://c.net/status",
            cardCode = "5011367226",
            networkName = "FADHA.NET_41 5G",
            attemptSeq = 3,
            notificationPoster = { _, _, _ -> postedCount++ }
        )
        assertEquals(0, postedCount)

        val lackEvent = app.silentLoginShadowDiagnosticStore.events.value.lastOrNull()
        assertNotNull(lackEvent)
        assertEquals(SilentLoginShadowEventType.BALANCE_NOT_AVAILABLE, lackEvent?.eventType)
        assertEquals(LoginMode.PREVIEW.name, lackEvent?.loginMode)
        assertEquals(
            SilentLoginShadowDiagnosticStore.REASON_PAGE_LACKS_BALANCE_FIELDS,
            lackEvent?.reason
        )

        // Case B: null JSON (timeout/parse failure) on confirmed status URL
        val timeoutObservation = PortalBrowserActivity.evaluatePreviewPortalObservation(
            pageUrl = "http://c.net/status.html",
            initialLoginUrl = "http://c.net/login",
            wasCodeSubmitted = true,
            inspectorJson = null
        )
        assertTrue(timeoutObservation.isConfirmedLoginSuccess)
        assertEquals(
            SilentLoginShadowDiagnosticStore.REASON_BALANCE_TIMEOUT_OR_PARSE_FAILURE,
            timeoutObservation.failureReason
        )
    }

    @Test
    fun `04 portal page without login input and with remaining balance records BALANCE_EXTRACTED and updates SettingsDataStore`() = runBlocking {
        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 203L,
            rawSsid = "FADHA.NET_41 5G",
            rawBssid = "AA:BB:CC:11:22:33",
            isCaptive = true,
            isValidated = false
        )

        val statusWithBalanceJson = JSONObject().apply {
            put("hasLoginInput", false)
            put("hasLogoutButton", true)
            put("hasBalanceKeywords", true)
            put("hasErrorKeywords", false)
            put("remainingBalanceRaw", "123 MB")
            put("remainingTimeRaw", "15m")
            put("statusDetails", "الرصيد: 123 MB")
            put("url", "http://c.net/status")
        }

        val observation = PortalBrowserActivity.evaluatePreviewPortalObservation(
            pageUrl = "http://c.net/status",
            initialLoginUrl = "http://c.net/login",
            wasCodeSubmitted = false,
            inspectorJson = statusWithBalanceJson
        )

        assertTrue(observation.isConfirmedLoginSuccess)
        assertTrue(observation.hasBalanceData)
        assertTrue(observation.balanceText.contains("123"))

        val postedNotifications = mutableListOf<Pair<Int, Notification>>()
        val recorded = PortalBrowserActivity.handlePreviewConfirmedSuccessAndBalance(
            context = app,
            extractionResult = observation,
            pageUrl = "http://c.net/status?token=secret123",
            cardCode = "5011367226",
            networkName = "FADHA.NET_41 5G",
            attemptSeq = 4,
            notificationPoster = { _, id, n -> postedNotifications += id to n }
        )

        assertTrue(recorded)
        assertEquals(1, postedNotifications.size)
        assertEquals(4004, postedNotifications.first().first)

        val settings = app.settingsDataStore.settingsFlow.first()
        assertEquals(observation.balanceText, settings.lastBalanceText)
        assertEquals(observation.timeLeftText, settings.lastTimeLeftText)
        assertEquals("FADHA.NET_41 5G", settings.lastBalanceNetwork)
        assertEquals("5011367226", settings.lastBalanceCode)

        val diagEvent = app.silentLoginShadowDiagnosticStore.events.value.lastOrNull()
        assertNotNull(diagEvent)
        assertEquals(SilentLoginShadowEventType.BALANCE_EXTRACTED, diagEvent?.eventType)
        assertEquals(LoginMode.PREVIEW.name, diagEvent?.loginMode)
        assertEquals("c.net", diagEvent?.portalHost)
        assertFalse(diagEvent?.balanceSummary.isNullOrBlank())
        assertTrue(diagEvent!!.balanceSummary.length <= 48)
        assertFalse(app.silentLoginShadowDiagnosticStore.exportSafeSummary().contains("5011367226"))
    }

    @Test
    fun `05 page with login input visible never records BALANCE_EXTRACTED`() = runBlocking {
        val loginFormJson = JSONObject().apply {
            put("hasLoginInput", true)
            put("hasLogoutButton", true)
            put("hasBalanceKeywords", true)
            put("hasErrorKeywords", false)
            put("remainingBalanceRaw", "500 MB")
            put("remainingTimeRaw", "30m")
            put("url", "http://c.net/status")
        }

        val observation = PortalBrowserActivity.evaluatePreviewPortalObservation(
            pageUrl = "http://c.net/status",
            initialLoginUrl = "http://c.net/login",
            wasCodeSubmitted = true,
            inspectorJson = loginFormJson
        )

        assertFalse(observation.isConfirmedLoginSuccess)
        assertFalse(observation.hasBalanceData)

        PortalBrowserActivity.handlePreviewConfirmedSuccessAndBalance(
            context = app,
            extractionResult = observation,
            pageUrl = "http://c.net/status",
            cardCode = "5011367226",
            networkName = "FADHA.NET_41 5G",
            attemptSeq = 5
        )
        assertFalse(
            app.silentLoginShadowDiagnosticStore.events.value.any {
                it.eventType == SilentLoginShadowEventType.BALANCE_EXTRACTED
            }
        )
    }

    @Test
    fun `06 javascript host guard blocks non-portal external hosts probe URLs and blank schemes`() {
        assertFalse(
            PortalBrowserActivity.isSafePortalHostForJs(
                targetUrl = "https://www.google.com/search?q=test",
                expectedPortalUrlOrHost = "http://c.net/login",
                startGatewayUrl = "http://10.0.0.1"
            )
        )
        assertFalse(
            PortalBrowserActivity.isSafePortalHostForJs(
                targetUrl = "https://m.youtube.com/watch?v=abc",
                expectedPortalUrlOrHost = "http://c.net/login",
                startGatewayUrl = "http://10.0.0.1"
            )
        )
        assertFalse(
            PortalBrowserActivity.isSafePortalHostForJs(
                targetUrl = "http://connectivitycheck.gstatic.com/generate_204",
                expectedPortalUrlOrHost = "http://10.0.0.1",
                startGatewayUrl = "http://10.0.0.1"
            )
        )
        assertFalse(
            PortalBrowserActivity.isSafePortalHostForJs(
                targetUrl = "about:blank",
                expectedPortalUrlOrHost = "http://c.net/login",
                startGatewayUrl = "http://10.0.0.1"
            )
        )
        assertFalse(
            PortalBrowserActivity.isSafePortalHostForJs(
                targetUrl = "http://unrelated-domain.com/status",
                expectedPortalUrlOrHost = "http://c.net/login",
                startGatewayUrl = "http://10.0.0.1"
            )
        )
        assertTrue(
            PortalBrowserActivity.isSafePortalHostForJs(
                targetUrl = "http://c.net/status",
                expectedPortalUrlOrHost = "http://c.net/login",
                startGatewayUrl = "http://10.0.0.1"
            )
        )
        assertTrue(
            PortalBrowserActivity.isSafePortalHostForJs(
                targetUrl = "http://10.0.0.1/status.html",
                expectedPortalUrlOrHost = "10.0.0.1",
                startGatewayUrl = "http://10.0.0.1"
            )
        )
    }

    @Test
    fun `07 shared expanded notification helper deduplicates preview notification when silent flow already active or posted`() {
        var nowMs = 1_000_000L
        var count = 0
        val poster: (Context, Int, Notification) -> Unit = { _, _, _ -> count++ }

        val silentPosted = PortalSuccessNotificationHelper.postSuccessNotification(
            context = app,
            title = "✅ تم الاتصال بالشبكة",
            balanceText = "123 ميجا",
            timeLeftText = "15 دقيقة",
            networkName = "FADHA.NET_41 5G",
            cardCode = "5011367226",
            source = PortalSuccessNotificationHelper.NotificationSource.SILENT,
            timeProvider = { nowMs },
            notificationPoster = poster
        )
        assertTrue(silentPosted)
        assertEquals(1, count)

        // Preview notification for same card within dedupe window must be suppressed
        nowMs += 2_000L
        val previewDup = PortalSuccessNotificationHelper.postSuccessNotification(
            context = app,
            title = "✅ تم الاتصال بالشبكة",
            balanceText = "123 ميجا",
            timeLeftText = "15 دقيقة",
            networkName = "FADHA.NET_41 5G",
            cardCode = "5011367226",
            source = PortalSuccessNotificationHelper.NotificationSource.PREVIEW,
            timeProvider = { nowMs },
            notificationPoster = poster
        )
        assertFalse(previewDup)
        assertEquals(1, count)

        // Active SilentLoginState.Connecting also suppresses Preview notification
        CardDispatchCoordinator.updateSilentLoginState(
            SilentLoginState.Connecting(code = "99887766", networkName = "FADHA.NET_41 5G")
        )
        nowMs += 60_000L
        val suppressedWhileSilentActive = PortalSuccessNotificationHelper.postSuccessNotification(
            context = app,
            title = "✅ تم الاتصال بالشبكة",
            balanceText = "900 ميجا",
            timeLeftText = "2 ساعة",
            networkName = "FADHA.NET_41 5G",
            cardCode = "99887766",
            source = PortalSuccessNotificationHelper.NotificationSource.PREVIEW,
            timeProvider = { nowMs },
            notificationPoster = poster
        )
        assertFalse(suppressedWhileSilentActive)
        assertEquals(1, count)
    }
}
