package com.example.service

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.KartiApplication
import com.example.data.local.LastCardByProviderStore
import com.example.data.local.PortalSaveVerificationInput
import com.example.session.diagnostics.LastCardDiagnosticStore
import com.example.session.diagnostics.LastCardIdentitySource
import com.example.session.diagnostics.LastCardSaveRejectedReason
import com.example.session.diagnostics.LastCardSaveResultStatus
import com.example.session.diagnostics.LastCardSuccessEvidence
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SilentPortalLoginServiceSaveTest {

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
        app.networkSessionRepository.reset()
        app.settingsDataStore.setLastNetworkName("")
        CardDispatchCoordinator.clearPendingCode()
        CardDispatchCoordinator.clearSilentLoginState()
    }

    @Test
    fun `01 first silent success saves via ATTEMPT_SNAPSHOT with diagnostic note when NetworkSession stays unavailable`() = runBlocking {
        // Attempt captured trusted SSID from bubble/intent while NetworkSession wasn't populated yet
        val snapshot = SilentPortalLoginService.freezeAttemptSnapshot(
            context = app,
            attemptId = 1L,
            cardCode = "6723112294",
            fallbackSsid = "FADHA.NET_41 5G"
        )

        // NetworkSession still reports missing SSID ("غير متاح") at success time
        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 301L,
            rawSsid = "غير متاح",
            rawBssid = null,
            isCaptive = true,
            isValidated = false
        )

        val outcome = SilentPortalLoginService.commitLastCardForConfirmedAttemptAsync(
            context = app,
            attempt = snapshot,
            portalUrl = "http://c.net/status",
            successEvidence = LastCardSuccessEvidence.LOGOUT_CONTROL,
            waitForSessionTimeoutMs = 40L,
            pollIntervalMs = 10L,
            liveWifiSsidProvider = { "" }
        )

        assertTrue(outcome.saved)
        assertEquals("FADHA", outcome.providerKey)
        assertEquals(LastCardIdentitySource.ATTEMPT_SNAPSHOT, outcome.identitySource)
        assertEquals("6723112294", LastCardByProviderStore.getLastCardByProvider(app, "FADHA")?.code)

        val diag = LastCardDiagnosticStore.getInstance(app)
        assertEquals(LastCardIdentitySource.ATTEMPT_SNAPSHOT, diag.snapshot.value.lastSaveIdentitySource)
        assertTrue(diag.snapshot.value.lastSaveIdentityNote.contains("ATTEMPT_SNAPSHOT"))
        val exported = diag.exportSafeSummary()
        assertTrue(exported.contains("Identity source for save=ATTEMPT_SNAPSHOT"))
        assertTrue(exported.contains("saved_via_attempt_snapshot_delayed_network_session"))
    }

    @Test
    fun `02 ready NetworkSession saves with NETWORK_SESSION as Identity source for save`() = runBlocking {
        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 302L,
            rawSsid = "FADHA.NET_41 5G",
            rawBssid = "AA:BB:CC:11:22:33",
            isCaptive = true,
            isValidated = false
        )

        val snapshot = SilentPortalLoginService.freezeAttemptSnapshot(
            context = app,
            attemptId = 2L,
            cardCode = "5011367226"
        )
        val outcome = SilentPortalLoginService.commitLastCardForConfirmedAttemptAsync(
            context = app,
            attempt = snapshot,
            portalUrl = "http://c.net/status",
            successEvidence = LastCardSuccessEvidence.BALANCE_DATA,
            waitForSessionTimeoutMs = 40L,
            pollIntervalMs = 10L
        )

        assertTrue(outcome.saved)
        assertEquals(LastCardIdentitySource.NETWORK_SESSION, outcome.identitySource)
        assertEquals("FADHA", outcome.providerKey)
        assertEquals(
            LastCardIdentitySource.NETWORK_SESSION,
            LastCardDiagnosticStore.getInstance(app).snapshot.value.lastSaveIdentitySource
        )
    }

    @Test
    fun `03 failure never saves last card regardless of identity source`() = runBlocking {
        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 303L,
            rawSsid = "FADHA.NET_41 5G",
            rawBssid = "AA:BB:CC:11:22:33",
            isCaptive = true,
            isValidated = false
        )

        val failDecision = LastCardByProviderStore.evaluatePortalLoginSuccessForSave(
            PortalSaveVerificationInput(
                wasActuallySubmitted = true,
                pageUrl = "http://c.net/login",
                hasLoginInput = true,
                bodyText = "الكرت غير صحيح",
                hasErrorKeywords = true,
                errorMessage = "الكرت غير صحيح",
                hasVerifiedInternetAccess = true
            )
        )
        assertFalse(failDecision.shouldSave)
        assertEquals(LastCardSaveRejectedReason.PORTAL_ERROR_DETECTED, failDecision.rejectedReason)
        assertNull(LastCardByProviderStore.getLastCardByProvider(app, "FADHA"))
    }

    @Test
    fun `04 SPIDER card never saves or overwrites under FADHA active NetworkSession`() = runBlocking {
        // Save valid FADHA card first
        assertTrue(
            LastCardByProviderStore.saveSuccessfulCardForAttempt(
                context = app,
                fixedSsid = "FADHA.NET_40",
                cardCode = "5011367226",
                identitySource = LastCardIdentitySource.NETWORK_SESSION,
                time = 1000L
            ).saved
        )

        // Active session is FADHA, attempt snapshot mistakenly attempts to save under SPIDER
        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 304L,
            rawSsid = "FADHA.NET_41 5G",
            rawBssid = "AA:BB:CC:11:22:33",
            isCaptive = true,
            isValidated = false
        )

        val mismatchOutcome = LastCardByProviderStore.saveSuccessfulCardForAttempt(
            context = app,
            fixedSsid = "SPIDER. NET_47_5G",
            fixedProviderKey = "SPIDER",
            cardCode = "8899776655",
            identitySource = LastCardIdentitySource.ATTEMPT_SNAPSHOT,
            time = 2000L
        )
        assertFalse(mismatchOutcome.saved)
        assertEquals(LastCardSaveRejectedReason.PROVIDER_MISMATCH, mismatchOutcome.rejectedReason)
        assertEquals("5011367226", LastCardByProviderStore.getLastCardByProvider(app, "FADHA")?.code)
        assertNull(LastCardByProviderStore.getLastCardByProvider(app, "SPIDER"))
    }

    @Test
    fun `05 cancelled attempt never saves last card`() = runBlocking {
        val decision = LastCardByProviderStore.evaluatePortalLoginSuccessForSave(
            PortalSaveVerificationInput(
                wasActuallySubmitted = false,
                pageUrl = "http://c.net/status",
                hasLoginInput = false,
                hasLogoutControl = true
            )
        )
        assertFalse(decision.shouldSave)
        assertNull(LastCardByProviderStore.getLastCardByProvider(app, "FADHA"))
    }

    @Test
    fun `06 duplicate success callback for same attempt does not double save`() = runBlocking {
        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 306L,
            rawSsid = "FADHA.NET_41 5G",
            rawBssid = "AA:BB:CC:11:22:33",
            isCaptive = true,
            isValidated = false
        )

        val snapshot = SilentPortalLoginService.freezeAttemptSnapshot(
            context = app,
            attemptId = 6L,
            cardCode = "6723112294"
        )
        val firstSave = SilentPortalLoginService.commitLastCardForConfirmedAttemptAsync(
            context = app,
            attempt = snapshot,
            portalUrl = "http://c.net/status",
            successEvidence = LastCardSuccessEvidence.LOGOUT_CONTROL,
            waitForSessionTimeoutMs = 20L,
            pollIntervalMs = 10L
        )
        assertTrue(firstSave.saved)

        val secondSave = SilentPortalLoginService.commitLastCardForConfirmedAttemptAsync(
            context = app,
            attempt = snapshot,
            portalUrl = "http://c.net/status",
            successEvidence = LastCardSuccessEvidence.LOGOUT_CONTROL,
            waitForSessionTimeoutMs = 20L,
            pollIntervalMs = 10L
        )
        assertFalse(secondSave.saved)
        assertEquals(LastCardSaveResultStatus.SKIPPED, secondSave.status)
        assertEquals(LastCardSaveRejectedReason.DUPLICATE_SAVE_SUPPRESSED, secondSave.rejectedReason)
        assertEquals("6723112294", LastCardByProviderStore.getLastCardByProvider(app, "FADHA")?.code)
    }
}
