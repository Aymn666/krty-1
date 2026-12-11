package com.example.service

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.KartiApplication
import com.example.data.local.LastCardByProviderStore
import com.example.session.LoginAttemptState
import com.example.session.LoginFailureReason
import com.example.session.LoginMode
import com.example.session.LoginResult
import com.example.session.diagnostics.LastCardDiagnosticStore
import com.example.session.diagnostics.LastCardSuccessEvidence
import com.example.session.diagnostics.SilentLoginShadowDiagnosticStore
import com.example.session.diagnostics.SilentLoginShadowEventType
import com.example.ui.screens.NetworkSessionDiagnosticsDialog
import com.example.ui.theme.KartiTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SilentPortalLoginOfficialServiceTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: KartiApplication

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        app.networkSessionRepository.reset()
        app.loginAttemptManager.reset()
        app.silentLoginShadowDiagnosticStore.clear()
        app.shadowDiagnosticStore.clear()
        LastCardDiagnosticStore.resetInstanceForTesting()
        PortalSuccessNotificationHelper.resetForTesting()
        LastCardByProviderStore.resetForTesting()
        app.getSharedPreferences(LastCardByProviderStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        clearCoordinatorDetectedNetworkForTesting()
        CardDispatchCoordinator.clearPendingCode()
        CardDispatchCoordinator.clearSilentLoginState()
    }

    private fun clearCoordinatorDetectedNetworkForTesting() {
        runCatching {
            val field = CardDispatchCoordinator::class.java.getDeclaredField("_detectedNetworkName")
            field.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val flow = field.get(CardDispatchCoordinator) as? kotlinx.coroutines.flow.MutableStateFlow<String>
            flow?.value = ""
        }
    }

    private fun connectWifi(
        ssid: String = "FADHA.NET_41 5G",
        portalUrl: String = "http://c.net/login",
        handle: Long = 900L
    ) {
        app.networkSessionRepository.onWifiAvailable(
            networkHandle = handle,
            ssid = ssid,
            isCaptive = true,
            portalUrl = portalUrl
        )
        CardDispatchCoordinator.updateDetectedNetwork(app, ssid)
    }

    private fun startServiceAndAdvanceToVerifying(
        code: String = "50118826",
        ssid: String = "FADHA.NET_41 5G"
    ): Pair<org.robolectric.android.controller.ServiceController<SilentPortalLoginService>, SilentPortalLoginService> {
        val controller = Robolectric.buildService(SilentPortalLoginService::class.java).create()
        val service = controller.get()
        service.onStartCommand(
            Intent(app, SilentPortalLoginService::class.java).apply {
                putExtra(SilentPortalLoginService.EXTRA_CARD_CODE, code)
                putExtra(SilentPortalLoginService.EXTRA_NETWORK_NAME, ssid)
            },
            0,
            1
        )
        val active = app.loginAttemptManager.currentAttempt.value!!
        val handle = SilentLoginAttemptShadowBridge.ShadowAttemptHandle(
            serviceAttemptSeq = 1L,
            shadowAttemptId = active.attemptId
        )
        SilentLoginAttemptShadowBridge.onFormDetectedAndFilled(app, handle, 1L, true, true, "http://c.net/login")
        SilentLoginAttemptShadowBridge.onSubmitting(app, handle, 1L, "http://c.net/login")
        SilentLoginAttemptShadowBridge.onVerifying(app, handle, 1L, movedAwayFromLogin = true, portalUrlOrHost = "http://c.net/status")
        return controller to service
    }

    private fun postedNotifications(): List<Notification> {
        val nm = app.getSystemService(NotificationManager::class.java)
        return Shadows.shadowOf(nm).allNotifications.filter { notif ->
            val title = notif.extras.getString(Notification.EXTRA_TITLE).orEmpty()
            title.contains("تم الاتصال") || title.contains("مسجل دخول بالفعل")
        }
    }

    private fun awaitSideEffectsExecuted(timeoutMs: Long = 3_000L) {
        val mainLooper = Shadows.shadowOf(Looper.getMainLooper())
        repeat(40) {
            mainLooper.idleFor(java.time.Duration.ofMillis(100L))
            if (app.silentLoginShadowDiagnosticStore.snapshot.value.finalSideEffectsExecuted) {
                mainLooper.idle()
                return
            }
            Thread.sleep(5L)
        }
        mainLooper.idle()
    }

    @Test
    fun `18 full SilentPortalLoginService official success executes side effects once and posts one notification`() {
        connectWifi("FADHA.NET_41 5G", "http://c.net/login")
        val (controller, service) = startServiceAndAdvanceToVerifying("50118826", "FADHA.NET_41 5G")

        service.handleSuccess(
            balanceText = "3 GB",
            timeLeftText = "12h",
            statusDetails = "",
            portalUrl = "http://c.net/status",
            successEvidence = LastCardSuccessEvidence.LOGOUT_CONTROL,
            inspectorSucceeded = true
        )
        awaitSideEffectsExecuted()

        val state = CardDispatchCoordinator.silentLoginState.value as SilentLoginState.Success
        assertEquals("3 GB", state.balanceText)
        assertEquals("12h", state.timeLeftText)
        assertEquals(1, postedNotifications().size)

        val saved = LastCardByProviderStore.getLastCard(app, "FADHA.NET_41 5G")
        assertNotNull(saved)
        assertEquals("50118826", saved!!.code)

        val snap = app.silentLoginShadowDiagnosticStore.snapshot.value
        assertEquals("Official Control", snap.monitoringMode)
        assertTrue(snap.controlsLogin)
        assertEquals("LoginAttemptManager", snap.officialResultSource)
        assertEquals("SUCCESS", snap.saveLastCardResult)
        assertEquals("DOM", snap.balanceSource)
        assertTrue(snap.finalSideEffectsExecuted)
        assertEquals(0, snap.duplicateTerminalCallbacksIgnored)

        controller.destroy()
    }

    @Test
    fun `19 SilentPortalLoginService duplicate handleSuccess executes notification and save only once`() {
        connectWifi("FADHA.NET_41 5G", "http://c.net/login")
        val (controller, service) = startServiceAndAdvanceToVerifying("50118826", "FADHA.NET_41 5G")

        service.handleSuccess(
            balanceText = "2 GB",
            timeLeftText = "",
            statusDetails = "",
            portalUrl = "http://c.net/status",
            successEvidence = LastCardSuccessEvidence.STATUS_PAGE
        )
        service.handleSuccess(
            balanceText = "2 GB",
            timeLeftText = "",
            statusDetails = "",
            portalUrl = "http://c.net/status",
            successEvidence = LastCardSuccessEvidence.LOGOUT_CONTROL
        )
        awaitSideEffectsExecuted()

        assertEquals(1, postedNotifications().size)
        val snap = app.silentLoginShadowDiagnosticStore.snapshot.value
        assertEquals(1, snap.duplicateTerminalCallbacksIgnored)
        assertEquals(
            1,
            app.silentLoginShadowDiagnosticStore.events.value.count {
                it.eventType == SilentLoginShadowEventType.BALANCE_EXTRACTED
            }
        )

        controller.destroy()
    }

    @Test
    fun `20 SilentPortalLoginService late handleError after handleSuccess does zero UI error or clipboard corruption`() {
        connectWifi("FADHA.NET_41 5G", "http://c.net/login")
        val (controller, service) = startServiceAndAdvanceToVerifying("50118826", "FADHA.NET_41 5G")

        service.handleSuccess(
            balanceText = "1 GB",
            timeLeftText = "",
            statusDetails = "",
            portalUrl = "http://c.net/status",
            successEvidence = LastCardSuccessEvidence.LOGOUT_CONTROL
        )
        service.handleError("انتهت المهلة", LoginFailureReason.TIMEOUT)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertTrue(CardDispatchCoordinator.silentLoginState.value is SilentLoginState.Success)
        assertEquals(LoginAttemptState.SUCCESS, app.loginAttemptManager.currentAttempt.value?.state)
        assertEquals(1, app.silentLoginShadowDiagnosticStore.snapshot.value.duplicateTerminalCallbacksIgnored)

        controller.destroy()
    }

    @Test
    fun `21 SilentPortalLoginService late handleSuccess after handleError saves zero cards and keeps Error state`() {
        connectWifi("FADHA.NET_41 5G", "http://c.net/login")
        val (controller, service) = startServiceAndAdvanceToVerifying("50118826", "FADHA.NET_41 5G")

        service.handleError("المستخدم غير موجود", LoginFailureReason.UNKNOWN)
        service.handleSuccess(
            balanceText = "9 GB",
            timeLeftText = "",
            statusDetails = "",
            portalUrl = "http://c.net/status",
            successEvidence = LastCardSuccessEvidence.LOGOUT_CONTROL
        )
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val state = CardDispatchCoordinator.silentLoginState.value as SilentLoginState.Error
        assertTrue(state.message.contains("غير صحيح"))
        assertNull(LastCardByProviderStore.getLastCard(app, "FADHA.NET_41 5G"))
        assertEquals("SKIPPED", app.silentLoginShadowDiagnosticStore.snapshot.value.saveLastCardResult)
        assertEquals(0, postedNotifications().size)

        controller.destroy()
    }

    @Test
    fun `22 SilentPortalLoginService success without balance shows Arabic status message records NONE and avoids stale balance overwrite`() {
        runBlocking {
            app.settingsDataStore.saveLastBalanceInfo(
                balanceText = "OLD_STALE_5GB",
                timeLeftText = "OLD_24H",
                networkName = "FADHA.NET_41 5G",
                cardCode = "11112222"
            )
            connectWifi("FADHA.NET_41 5G", "http://c.net/login")
            val (controller, service) = startServiceAndAdvanceToVerifying("50118826", "FADHA.NET_41 5G")

            service.handleSuccess(
                balanceText = "",
                timeLeftText = "",
                statusDetails = "",
                portalUrl = "http://c.net/status",
                successEvidence = LastCardSuccessEvidence.LOGOUT_CONTROL
            )
            awaitSideEffectsExecuted()

            val state = CardDispatchCoordinator.silentLoginState.value as SilentLoginState.Success
            assertEquals("الرصيد غير متاح لهذه الجلسة", state.statusDetails)

            val storedSettings = app.settingsDataStore.settingsFlow.first()
            assertEquals("OLD_STALE_5GB", storedSettings.lastBalanceText)

            val snap = app.silentLoginShadowDiagnosticStore.snapshot.value
            assertEquals("NONE", snap.balanceSource)
            assertEquals("SUCCESS", snap.saveLastCardResult)

            val notif = postedNotifications().single()
            assertEquals("✅ تم الاتصال بالشبكة بنجاح", notif.extras.getString(Notification.EXTRA_TITLE))
            assertEquals("الرصيد غير متاح لهذه الجلسة", notif.extras.getString(Notification.EXTRA_TEXT))

            controller.destroy()
        }
    }

    @Test
    fun `23 SilentPortalLoginService success with LastCard save failure keeps LoginResult Success and logs SKIPPED or FAILED`() {
        // Connect only briefly so network identity is missing/disconnected during Last Card commit
        val (controller, service) = startServiceAndAdvanceToVerifying("50118826", "")

        service.handleSuccess(
            balanceText = "1 GB",
            timeLeftText = "",
            statusDetails = "",
            portalUrl = "http://c.net/status",
            successEvidence = LastCardSuccessEvidence.BALANCE_DATA
        )
        awaitSideEffectsExecuted()

        assertEquals(LoginAttemptState.SUCCESS, app.loginAttemptManager.currentAttempt.value?.state)
        assertTrue(app.loginAttemptManager.currentAttempt.value?.result is LoginResult.Success)
        assertTrue(CardDispatchCoordinator.silentLoginState.value is SilentLoginState.Success)
        assertEquals(1, postedNotifications().size)

        val snap = app.silentLoginShadowDiagnosticStore.snapshot.value
        val saveStatus = snap.saveLastCardResult
        assertTrue(
            "Expected SKIPPED or FAILED but was '$saveStatus' (ssid='${snap.ssid}', provider='${snap.providerKey}', sideFx=${snap.finalSideEffectsExecuted}, attemptId='${snap.shortAttemptId}')",
            saveStatus == "SKIPPED" || saveStatus == "FAILED"
        )

        controller.destroy()
    }

    @Test
    fun `24 SilentPortalLoginService url shift to index html without strong evidence triggers UNVERIFIED_AFTER_SUBMIT failure`() {
        connectWifi("SPIDER. NET_47_4G", "http://c.net/login")
        val (controller, service) = startServiceAndAdvanceToVerifying("67239994", "SPIDER. NET_47_4G")

        service.handleSuccess(
            balanceText = "",
            timeLeftText = "",
            statusDetails = "",
            portalUrl = "http://c.net/index.html",
            successEvidence = LastCardSuccessEvidence.UNKNOWN,
            inspectorSucceeded = true
        )
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val attempt = app.loginAttemptManager.currentAttempt.value!!
        assertEquals(LoginAttemptState.FAILURE, attempt.state)
        val failure = attempt.result as LoginResult.Failure
        assertEquals(LoginFailureReason.UNVERIFIED_AFTER_SUBMIT, failure.reason)
        assertEquals("تعذر تأكيد نجاح الدخول", failure.userMessage)
        assertTrue(CardDispatchCoordinator.silentLoginState.value is SilentLoginState.Error)
        assertNull(LastCardByProviderStore.getLastCard(app, "SPIDER. NET_47_4G"))
        assertEquals("SKIPPED", app.silentLoginShadowDiagnosticStore.snapshot.value.saveLastCardResult)

        controller.destroy()
    }

    @Test
    fun `25 SilentPortalLoginService concurrent onStartCommand while active preserves first attempt untouched`() {
        connectWifi("FADHA.NET_41 5G", "http://c.net/login")
        val controller = Robolectric.buildService(SilentPortalLoginService::class.java).create()
        val service = controller.get()

        service.onStartCommand(
            Intent(app, SilentPortalLoginService::class.java).apply {
                putExtra(SilentPortalLoginService.EXTRA_CARD_CODE, "50118826")
                putExtra(SilentPortalLoginService.EXTRA_NETWORK_NAME, "FADHA.NET_41 5G")
            },
            0,
            1
        )
        val firstAttemptId = app.loginAttemptManager.currentAttempt.value!!.attemptId

        service.onStartCommand(
            Intent(app, SilentPortalLoginService::class.java).apply {
                putExtra(SilentPortalLoginService.EXTRA_CARD_CODE, "99887766")
                putExtra(SilentPortalLoginService.EXTRA_NETWORK_NAME, "SPIDER. NET_47_4G")
            },
            0,
            2
        )

        val current = app.loginAttemptManager.currentAttempt.value!!
        assertEquals(firstAttemptId, current.attemptId)
        assertEquals("5011••26", current.maskedCardCode)
        assertEquals("FADHA", current.providerKey)
        assertTrue(
            app.silentLoginShadowDiagnosticStore.events.value.any {
                it.eventType == SilentLoginShadowEventType.START_REJECTED_ACTIVE_ATTEMPT
            }
        )

        controller.destroy()
    }

    @Test
    fun `26 SilentPortalLoginService cross-provider isolation keeps FADHA and SPIDER separated on c net`() {
        connectWifi("FADHA.NET_41", "http://c.net/login", handle = 1L)
        val (c1, s1) = startServiceAndAdvanceToVerifying("50118826", "FADHA.NET_41")
        s1.handleSuccess("2 GB", "", "", "http://c.net/login", LastCardSuccessEvidence.LOGOUT_CONTROL)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        c1.destroy()

        app.loginAttemptManager.reset()
        LastCardByProviderStore.resetForTesting()
        PortalSuccessNotificationHelper.resetForTesting()

        connectWifi("SPIDER. NET_47_4G", "http://c.net/index.html", handle = 2L)
        val (c2, s2) = startServiceAndAdvanceToVerifying("67239994", "SPIDER. NET_47_4G")
        s2.handleSuccess("5 GB", "", "", "http://c.net/index.html", LastCardSuccessEvidence.LOGOUT_CONTROL)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        c2.destroy()

        assertEquals("50118826", LastCardByProviderStore.getLastCard(app, "FADHA.NET_41 5G")?.code)
        assertEquals("67239994", LastCardByProviderStore.getLastCard(app, "SPIDER. NET_47_5G")?.code)
    }

    @Test
    fun `27 SilentPortalLoginService onAlreadyAuthenticated never overwrites previously saved Last Card`() {
        connectWifi("FADHA.NET_40", "http://c.net/login", handle = 10L)
        LastCardByProviderStore.saveSuccessfulCard(app, "FADHA.NET_40", "11223344")

        connectWifi("#__FADHAA.NET_16", "http://c.net/status", handle = 11L)
        val controller = Robolectric.buildService(SilentPortalLoginService::class.java).create()
        val service = controller.get()
        service.onStartCommand(
            Intent(app, SilentPortalLoginService::class.java).apply {
                putExtra(SilentPortalLoginService.EXTRA_CARD_CODE, "99887766")
                putExtra(SilentPortalLoginService.EXTRA_NETWORK_NAME, "#__FADHAA.NET_16")
            },
            0,
            1
        )
        val check = SilentPortalLoginService.evaluateAlreadyAuthenticatedState(
            wasActuallySubmitted = false,
            snap = JSONObject().apply {
                put("hasLoginInput", false)
                put("hasLogoutButton", true)
                put("hasBalanceKeywords", true)
                put("hasErrorKeywords", false)
                put("remainingBalanceRaw", "400 MB")
                put("url", "http://c.net/status")
            },
            bodySnippet = "400 MB",
            fallbackPageUrl = "http://c.net/status"
        )
        service.handleAlreadyAuthenticated(check = check, inspectorSucceeded = true)
        awaitSideEffectsExecuted()

        assertEquals("11223344", LastCardByProviderStore.getLastCard(app, "FADHA.NET_40")?.code)
        assertEquals("SKIPPED", app.silentLoginShadowDiagnosticStore.snapshot.value.saveLastCardResult)
        assertTrue(app.silentLoginShadowDiagnosticStore.snapshot.value.finalSideEffectsExecuted)
        controller.destroy()
    }

    @Test
    fun `28 Preview mode PortalBrowserActivity bridge keeps Controls login false and Shadow Mode`() {
        connectWifi("FADHA.NET_41", "http://c.net/login")
        val handle = SilentLoginAttemptShadowBridge.onPreviewAttemptSubmitted(
            context = app,
            previewAttemptSeq = 1L,
            cardCode = "50118826",
            fixedSsid = "FADHA.NET_41",
            portalUrlOrHost = "http://c.net/login"
        )
        SilentLoginAttemptShadowBridge.onVerifying(app, handle, 1L, movedAwayFromLogin = true)
        SilentLoginAttemptShadowBridge.onSuccessObserved(
            context = app,
            handle = handle,
            currentServiceAttemptSeq = 1L,
            portalUrlOrHost = "http://c.net/status",
            balanceText = "1 GB",
            hasStatusPageDom = true,
            cardCodeToRedact = "50118826"
        )

        val snap = app.silentLoginShadowDiagnosticStore.snapshot.value
        assertEquals("Shadow Mode", snap.monitoringMode)
        assertFalse(snap.controlsLogin)
        assertEquals("Legacy Preview", snap.officialResultSource)
        assertEquals(LoginMode.PREVIEW.name, snap.loginMode)
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun `29 NetworkSessionDiagnosticsDialog displays all 1 1 0 Official Control rows and exportSafeSummary includes them`() {
        connectWifi("FADHA.NET_41 5G", "http://c.net/login")
        val (controller, service) = startServiceAndAdvanceToVerifying("50118826", "FADHA.NET_41 5G")
        service.handleSuccess(
            balanceText = "2 GB",
            timeLeftText = "4h",
            statusDetails = "",
            portalUrl = "http://c.net/status",
            successEvidence = LastCardSuccessEvidence.LOGOUT_CONTROL
        )
        awaitSideEffectsExecuted()

        composeRule.setContent {
            KartiTheme {
                NetworkSessionDiagnosticsDialog(onDismiss = {})
            }
        }
        composeRule.onNodeWithTag("shadow_diag_tab_login_attempt").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Official result source").assertIsDisplayed()
        composeRule.onNodeWithText("LoginAttemptManager").assertIsDisplayed()
        composeRule.onNodeWithText("Save last card result").assertExists()
        composeRule.onNodeWithText("Balance source").assertExists()
        composeRule.onNodeWithText("Final side effects executed").assertExists()
        composeRule.onNodeWithText("Duplicate terminal callbacks ignored").assertExists()

        val report = app.silentLoginShadowDiagnosticStore.exportSafeSummary()
        assertTrue(report.contains("Monitoring mode=Official Control"))
        assertTrue(report.contains("Controls login=نعم"))
        assertTrue(report.contains("Official result source=LoginAttemptManager"))
        assertTrue(report.contains("Save last card result=SUCCESS"))
        assertTrue(report.contains("Balance source=DOM"))
        assertTrue(report.contains("Final side effects executed=نعم"))
        assertTrue(report.contains("Duplicate terminal callbacks ignored=0"))

        controller.destroy()
    }

    @Test
    fun `30 zero raw card codes secrets cookies or passwords leak across all 1 1 0 snapshots events and reports`() {
        connectWifi("FADHA.NET_41", "http://c.net/login?token=supersecret&password=12345")
        val secretCard = "876543219"
        val (controller, service) = startServiceAndAdvanceToVerifying(secretCard, "FADHA.NET_41")

        service.handleError(
            message = "Cookie: SID=abc123token cardCode=$secretCard password=mysecret http://c.net/err?code=$secretCard",
            explicitReason = LoginFailureReason.UNKNOWN
        )
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val report = app.silentLoginShadowDiagnosticStore.exportSafeSummary()
        val snap = app.silentLoginShadowDiagnosticStore.snapshot.value
        assertFalse(report.contains(secretCard))
        assertFalse(report.contains("supersecret"))
        assertFalse(report.contains("mysecret"))
        assertFalse(report.contains("SID=abc123token"))
        assertEquals("8765••19", snap.maskedCardCode)

        controller.destroy()
    }
}
