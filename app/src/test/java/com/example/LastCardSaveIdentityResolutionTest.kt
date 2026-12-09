package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.LastCardByProviderStore
import com.example.service.CardDispatchCoordinator
import com.example.service.NetworkSessionShadowBridge
import com.example.session.diagnostics.LastCardDiagnosticEventType
import com.example.session.diagnostics.LastCardDiagnosticStore
import com.example.session.diagnostics.LastCardIdentitySource
import com.example.session.diagnostics.LastCardSaveRejectedReason
import com.example.session.diagnostics.LastCardSaveResultStatus
import com.example.session.diagnostics.LastCardSuccessEvidence
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
class LastCardSaveIdentityResolutionTest {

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
        LastCardDiagnosticStore.resetInstanceForTesting()
        app.networkSessionRepository.reset()
        app.settingsDataStore.setLastNetworkName("")
        CardDispatchCoordinator.clearPendingCode()
        CardDispatchCoordinator.clearSilentLoginState()
    }

    @Test
    fun `01 NETWORK_SESSION priority wins over active wifi query and attempt snapshot`() = runBlocking {
        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 101L,
            rawSsid = "FADHA.NET_41 5G",
            rawBssid = "AA:BB:CC:11:22:33",
            isCaptive = true,
            isValidated = false
        )

        val resolved = LastCardByProviderStore.resolveNetworkIdentityForSave(
            context = app,
            attemptFixedSsid = "SPIDER. NET_47_4G",
            attemptLatestResolvedSsid = "OTHER.NET_1",
            portalUrlHint = "http://c.net/login",
            waitForSessionTimeoutMs = 50L,
            pollIntervalMs = 10L,
            liveWifiSsidProvider = { "SPIDER. NET_99" }
        )

        assertEquals(LastCardIdentitySource.NETWORK_SESSION, resolved.source)
        assertEquals("FADHA.NET_41 5G", resolved.ssid)
        assertEquals("FADHA", resolved.providerKey)
    }

    @Test
    fun `02 ACTIVE_WIFI_QUERY fallback succeeds immediately when NetworkSession lacks SSID`() = runBlocking {
        // NetworkSession connected but SSID missing
        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 102L,
            rawSsid = null,
            rawBssid = null,
            isCaptive = true,
            isValidated = false
        )

        val resolved = LastCardByProviderStore.resolveNetworkIdentityForSave(
            context = app,
            attemptFixedSsid = "OTHER.NET_1",
            portalUrlHint = "http://c.net/login",
            waitForSessionTimeoutMs = 100L,
            pollIntervalMs = 20L,
            liveWifiSsidProvider = { "FADHAA.NeT-60 5G" }
        )

        assertEquals(LastCardIdentitySource.ACTIVE_WIFI_QUERY, resolved.source)
        assertEquals("FADHAA.NeT-60 5G", resolved.ssid)
        assertEquals("FADHA", resolved.providerKey)
    }

    @Test
    fun `03 ATTEMPT_SNAPSHOT fallback succeeds when session remains unready and live wifi unavailable`() = runBlocking {
        // Session still has missing SSID
        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 103L,
            rawSsid = "<unknown ssid>",
            rawBssid = null,
            isCaptive = true,
            isValidated = false
        )

        val resolved = LastCardByProviderStore.resolveNetworkIdentityForSave(
            context = app,
            attemptFixedSsid = "FADHA.NET_40",
            attemptLatestResolvedSsid = "FADHA.NET_41 5G",
            portalUrlHint = "http://c.net/status",
            waitForSessionTimeoutMs = 40L,
            pollIntervalMs = 10L,
            liveWifiSsidProvider = { "<unknown ssid>" }
        )

        assertEquals(LastCardIdentitySource.ATTEMPT_SNAPSHOT, resolved.source)
        assertEquals("FADHA.NET_41 5G", resolved.ssid)
        assertEquals("FADHA", resolved.providerKey)

        // Also verify delayed NetworkSession arrival during polling wins before ATTEMPT_SNAPSHOT
        val delayedJob = launch {
            delay(25L)
            NetworkSessionShadowBridge.dispatchNetworkAvailable(
                repository = app.networkSessionRepository,
                isWifiTransport = true,
                networkHandle = 103L,
                rawSsid = "SPIDER. NET_47_5G",
                rawBssid = "AA:BB:CC:11:22:44",
                isCaptive = true,
                isValidated = false
            )
        }
        val polledResolution = LastCardByProviderStore.resolveNetworkIdentityForSave(
            context = app,
            attemptFixedSsid = "FADHA.NET_40",
            portalUrlHint = "http://c.net/index.html",
            waitForSessionTimeoutMs = 250L,
            pollIntervalMs = 15L,
            liveWifiSsidProvider = { "" }
        )
        delayedJob.join()
        assertEquals(LastCardIdentitySource.NETWORK_SESSION, polledResolution.source)
        assertEquals("SPIDER", polledResolution.providerKey)
    }

    @Test
    fun `04 empty sources across all steps return NONE and skip save without settings lastNetworkName fallback`() = runBlocking {
        app.settingsDataStore.setLastNetworkName("FADHA.NET_40")
        CardDispatchCoordinator.updateDetectedNetwork(app, "FADHA.NET_40")

        val resolved = LastCardByProviderStore.resolveNetworkIdentityForSave(
            context = app,
            attemptFixedSsid = "",
            attemptLatestResolvedSsid = "",
            portalUrlHint = "http://c.net/status",
            waitForSessionTimeoutMs = 30L,
            pollIntervalMs = 10L,
            liveWifiSsidProvider = { "" }
        )

        assertEquals(LastCardIdentitySource.NONE, resolved.source)
        assertEquals("", resolved.ssid)
        assertEquals("", resolved.providerKey)

        val saveOutcome = LastCardByProviderStore.saveSuccessfulCardForAttempt(
            context = app,
            fixedSsid = resolved.ssid,
            fixedProviderKey = resolved.providerKey,
            cardCode = "6723112294",
            identitySource = resolved.source,
            successEvidence = LastCardSuccessEvidence.LOGOUT_CONTROL
        )
        assertFalse(saveOutcome.saved)
        assertEquals(LastCardSaveResultStatus.SKIPPED, saveOutcome.status)
        assertEquals(LastCardSaveRejectedReason.NO_TRUSTED_SSID, saveOutcome.rejectedReason)
        assertNull(LastCardByProviderStore.getLastCardByProvider(app, "FADHA"))
        assertTrue(
            LastCardDiagnosticStore.getInstance(app).events.value.any {
                it.eventType == LastCardDiagnosticEventType.LAST_CARD_SAVE_SKIPPED_NO_NETWORK
            }
        )
    }

    @Test
    fun `05 reject unknown ssid and Arabic unavailable label everywhere during resolution and save`() = runBlocking {
        val resolved = LastCardByProviderStore.resolveNetworkIdentityForSave(
            context = app,
            attemptFixedSsid = "غير متاح",
            attemptLatestResolvedSsid = "<unknown ssid>",
            portalUrlHint = "http://c.net/login",
            waitForSessionTimeoutMs = 30L,
            pollIntervalMs = 10L,
            liveWifiSsidProvider = { "غير متاح" }
        )

        assertEquals(LastCardIdentitySource.NONE, resolved.source)
        assertEquals("", resolved.ssid)
        assertEquals("", resolved.providerKey)

        val directUnavailableSave = LastCardByProviderStore.saveSuccessfulCardForAttempt(
            context = app,
            fixedSsid = "غير متاح",
            fixedProviderKey = "",
            cardCode = "5011367226",
            identitySource = LastCardIdentitySource.ATTEMPT_SNAPSHOT
        )
        assertFalse(directUnavailableSave.saved)
        assertEquals(LastCardSaveRejectedReason.NO_TRUSTED_SSID, directUnavailableSave.rejectedReason)

        val directUnknownSave = LastCardByProviderStore.saveSuccessfulCardForAttempt(
            context = app,
            fixedSsid = "<unknown ssid>",
            fixedProviderKey = "",
            cardCode = "5011367226",
            identitySource = LastCardIdentitySource.ATTEMPT_SNAPSHOT
        )
        assertFalse(directUnknownSave.saved)
        assertEquals(LastCardSaveRejectedReason.NO_TRUSTED_SSID, directUnknownSave.rejectedReason)
    }

    @Test
    fun `06 providerKey never uses portalHost portalUrl or c_net even when all Wi-Fi SSIDs are absent`() = runBlocking {
        val resolved = LastCardByProviderStore.resolveNetworkIdentityForSave(
            context = app,
            attemptFixedSsid = "http://c.net/login",
            attemptLatestResolvedSsid = "c.net",
            portalUrlHint = "http://c.net/index.html",
            waitForSessionTimeoutMs = 30L,
            pollIntervalMs = 10L,
            liveWifiSsidProvider = { "10.0.0.1" }
        )

        assertEquals(LastCardIdentitySource.NONE, resolved.source)
        assertEquals("", resolved.providerKey)

        val portalHostOutcome = LastCardByProviderStore.saveSuccessfulCardForAttempt(
            context = app,
            fixedSsid = "c.net",
            fixedProviderKey = "C.NET",
            cardCode = "5011367226",
            identitySource = LastCardIdentitySource.ATTEMPT_SNAPSHOT,
            portalHostEvidence = "c.net"
        )
        assertFalse(portalHostOutcome.saved)
        assertEquals(LastCardSaveRejectedReason.NO_TRUSTED_SSID, portalHostOutcome.rejectedReason)
        assertNull(LastCardByProviderStore.getLastCardByProvider(app, "C.NET"))
    }

    @Test
    fun `07 synchronous commit persists card immediately for subsequent read back`() = runBlocking {
        val outcome = LastCardByProviderStore.saveSuccessfulCardForAttempt(
            context = app,
            fixedSsid = "FADHA.NET_41 5G",
            cardCode = "6723112294",
            identitySource = LastCardIdentitySource.ATTEMPT_SNAPSHOT,
            portalHostEvidence = "c.net",
            successEvidence = LastCardSuccessEvidence.STATUS_PAGE
        )

        assertTrue(outcome.saved)
        assertEquals("FADHA", outcome.providerKey)
        assertEquals(LastCardIdentitySource.ATTEMPT_SNAPSHOT, outcome.identitySource)

        val storedCard = LastCardByProviderStore.getLastCardByProvider(app, "FADHA")
        assertEquals("6723112294", storedCard?.code)
        assertEquals("FADHA.NET_41 5G", storedCard?.ssid)

        val diag = LastCardDiagnosticStore.getInstance(app)
        assertEquals(LastCardIdentitySource.ATTEMPT_SNAPSHOT, diag.snapshot.value.lastSaveIdentitySource)
        val summary = diag.exportSafeSummary()
        assertTrue(summary.contains("Identity source for save=ATTEMPT_SNAPSHOT"))
        assertTrue(summary.contains("ATTEMPT_SNAPSHOT"))
    }
}
