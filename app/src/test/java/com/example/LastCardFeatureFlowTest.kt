package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.LastCardByProviderStore
import com.example.service.CardDispatchCoordinator
import com.example.service.NetworkSessionShadowBridge
import com.example.service.SilentLoginState
import com.example.service.SilentPortalLoginService
import com.example.session.diagnostics.LastCardDiagnosticEventType
import com.example.session.diagnostics.LastCardDiagnosticStore
import com.example.session.diagnostics.LastCardIdentitySource
import com.example.session.diagnostics.LastCardReadSource
import com.example.session.diagnostics.LastCardSaveResultStatus
import kotlinx.coroutines.runBlocking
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LastCardFeatureFlowTest {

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
        LastCardDiagnosticStore.resetInstanceForTesting()
        app.networkSessionRepository.reset()
        app.cardHistoryRepository.clearAll()
        app.settingsDataStore.setLastNetworkName("")
        CardDispatchCoordinator.clearPendingCode()
        CardDispatchCoordinator.clearSilentLoginState()
        CardDispatchCoordinator.setBubbleRunning(false)
    }

    @Test
    fun `01 save card on FADHA NET 40 and read back on FADHA NET 40`() {
        val outcome = LastCardByProviderStore.saveSuccessfulCardForAttempt(
            context = app,
            fixedSsid = "FADHA.NET_40",
            cardCode = "5011367226",
            identitySource = LastCardIdentitySource.NETWORK_SESSION,
            time = 1_700_000_100_000L
        )
        assertTrue(outcome.saved)
        assertEquals("FADHA", outcome.providerKey)
        assertEquals("last_card_code_FADHA", outcome.storedKey)

        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 101L,
            rawSsid = "FADHA.NET_40",
            rawBssid = "AA:BB:CC:11:22:33",
            isCaptive = true,
            isValidated = false
        )

        val lookup = LastCardByProviderStore.readQuickMenuCardSync(app)
        assertNotNull(lookup.card)
        assertEquals("5011367226", lookup.card?.code)
        assertEquals("FADHA", lookup.identity.providerKey)
        assertEquals(LastCardIdentitySource.NETWORK_SESSION, lookup.identity.source)
        assertEquals(LastCardReadSource.SHARED_PREFERENCES, lookup.readSource)
    }

    @Test
    fun `02 read FADHA card on FADHA NET 41 5G`() {
        assertTrue(LastCardByProviderStore.saveSuccessfulCard(app, "FADHA.NET_40", "5011367226"))

        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 102L,
            rawSsid = "FADHA.NET_41 5G",
            rawBssid = "AA:BB:CC:11:22:33",
            isCaptive = true,
            isValidated = false
        )

        val lookup = LastCardByProviderStore.readQuickMenuCardSync(app)
        assertEquals("5011367226", lookup.card?.code)
        assertEquals("FADHA", lookup.identity.providerKey)
    }

    @Test
    fun `03 read FADHA card on #__FADHAA NET_16`() {
        assertTrue(LastCardByProviderStore.saveSuccessfulCard(app, "FADHA.NET_40", "5011367226"))

        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 103L,
            rawSsid = "#__FADHAA.NET_16",
            rawBssid = "AA:BB:CC:11:22:33",
            isCaptive = true,
            isValidated = false
        )

        val lookup = LastCardByProviderStore.readQuickMenuCardSync(app)
        assertEquals("5011367226", lookup.card?.code)
        assertEquals("FADHA", lookup.identity.providerKey)
    }

    @Test
    fun `04 read FADHA card on FADHAA NeT-60 5G`() {
        assertTrue(LastCardByProviderStore.saveSuccessfulCard(app, "FADHA.NET_40", "5011367226"))

        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 104L,
            rawSsid = "FADHAA.NeT-60 5G",
            rawBssid = "AA:BB:CC:11:22:33",
            isCaptive = true,
            isValidated = false
        )

        val lookup = LastCardByProviderStore.readQuickMenuCardSync(app)
        assertEquals("5011367226", lookup.card?.code)
        assertEquals("FADHA", lookup.identity.providerKey)
    }

    @Test
    fun `05 do not read FADHA card on SPIDER NET_47_4G`() {
        assertTrue(LastCardByProviderStore.saveSuccessfulCard(app, "FADHA.NET_40", "5011367226"))

        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 105L,
            rawSsid = "SPIDER. NET_47_4G",
            rawBssid = "AA:BB:CC:11:22:44",
            isCaptive = true,
            isValidated = false
        )

        val lookup = LastCardByProviderStore.readQuickMenuCardSync(app)
        assertNull(lookup.card)
        assertEquals("SPIDER", lookup.identity.providerKey)
        assertEquals("لا يوجد كرت سابق لهذه الشبكة", lookup.disableReason)
    }

    @Test
    fun `06 prefer NetworkSessionRepository identity over coordinator and settings store`() = runBlocking {
        app.settingsDataStore.setLastNetworkName("OLD_NET_1")
        CardDispatchCoordinator.updateDetectedNetwork(app, "SPIDER. NET_47_4G")
        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 106L,
            rawSsid = "FADHA.NET_41 5G",
            rawBssid = "AA:BB:CC:11:22:33",
            isCaptive = true,
            isValidated = false
        )

        val resolved = LastCardByProviderStore.resolveLastCardIdentity(
            context = app,
            "STALE_FALLBACK_NET"
        )
        assertEquals("FADHA.NET_41 5G", resolved.ssid)
        assertEquals("FADHA", resolved.providerKey)
        assertEquals(LastCardIdentitySource.NETWORK_SESSION, resolved.source)
    }

    @Test
    fun `07 fallback safely to current attempt submittedNetworkName when NetworkSessionRepository lacks identity`() {
        // Session has no SSID yet (fresh / unavailable)
        val resolved = LastCardByProviderStore.resolveLastCardIdentity(
            context = app,
            "FADHA.NET_41",
            allowDetectedCoordinatorFallback = false
        )
        assertEquals("FADHA.NET_41", resolved.ssid)
        assertEquals("FADHA", resolved.providerKey)
        assertEquals(LastCardIdentitySource.LEGACY_FALLBACK, resolved.source)
    }

    @Test
    fun `08 reject stale SSID from previously disconnected session and settings store`() = runBlocking {
        app.settingsDataStore.setLastNetworkName("FADHA.NET_40")
        CardDispatchCoordinator.updateDetectedNetwork(app, "FADHA.NET_40")
        assertTrue(LastCardByProviderStore.saveSuccessfulCard(app, "FADHA.NET_40", "5011367226"))

        // Connect and then explicitly disconnect in NetworkSessionRepository
        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 108L,
            rawSsid = "FADHA.NET_40",
            rawBssid = "AA:BB:CC:11:22:33",
            isCaptive = true,
            isValidated = false
        )
        NetworkSessionShadowBridge.dispatchNetworkLost(
            repository = app.networkSessionRepository,
            networkHandle = 108L
        )

        val lookup = LastCardByProviderStore.readQuickMenuCardSync(app)
        assertNull(lookup.card)
        assertEquals("", lookup.identity.providerKey)
        assertEquals(LastCardIdentitySource.NONE, lookup.identity.source)
    }

    @Test
    fun `09 freeze attempt card and network and commit synchronously before clearing state`() {
        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 109L,
            rawSsid = "FADHA.NET_41 5G",
            rawBssid = "AA:BB:CC:11:22:33",
            isCaptive = true,
            isValidated = false
        )

        val snapshot = SilentPortalLoginService.freezeAttemptSnapshot(
            context = app,
            attemptId = 1L,
            cardCode = "5011367226"
        )
        assertEquals("5011367226", snapshot.fixedCardCode)
        assertEquals("FADHA.NET_41 5G", snapshot.fixedSsid)
        assertEquals("FADHA", snapshot.fixedProviderKey)
        assertEquals(LastCardIdentitySource.NETWORK_SESSION, snapshot.identitySource)

        // Even if Wi-Fi drops right as portal validation redirects / state clears,
        // frozen snapshot commits synchronously using captured provider/SSID.
        NetworkSessionShadowBridge.dispatchNetworkLost(
            repository = app.networkSessionRepository,
            networkHandle = 109L
        )

        val saveOutcome = SilentPortalLoginService.commitLastCardForConfirmedAttempt(
            context = app,
            attempt = snapshot
        )
        assertTrue(saveOutcome.saved)
        assertEquals("FADHA", saveOutcome.providerKey)
        assertEquals("5011367226", LastCardByProviderStore.getLastCardByProvider(app, "FADHA")?.code)
    }

    @Test
    fun `10 updatesFlow increments immediately after saving a new card so Quick Menu refreshes`() {
        val beforeVersion = LastCardByProviderStore.updatesFlow.value

        LastCardByProviderStore.saveSuccessfulCardForAttempt(
            context = app,
            fixedSsid = "FADHA.NET_40",
            cardCode = "6601164252",
            identitySource = LastCardIdentitySource.NETWORK_SESSION
        )

        val afterFirstVersion = LastCardByProviderStore.updatesFlow.value
        assertTrue(afterFirstVersion > beforeVersion)

        LastCardByProviderStore.saveSuccessfulCardForAttempt(
            context = app,
            fixedSsid = "FADHA.NET_41 5G",
            cardCode = "5011367226",
            identitySource = LastCardIdentitySource.NETWORK_SESSION
        )
        assertTrue(LastCardByProviderStore.updatesFlow.value > afterFirstVersion)
        assertEquals("5011367226", LastCardByProviderStore.getLastCard(app, "FADHAA.NeT-60 5G")?.code)
    }

    @Test
    fun `11 re-read on session or provider change and migrate Room fallback once skipping blank networks`() = runBlocking {
        // Submitted card with blank networkName must NEVER match
        app.cardHistoryRepository.saveScannedCard(
            cardCode = "9999999999",
            networkName = "",
            isAutoSubmitted = true
        )
        // Submitted card on FADHA
        app.cardHistoryRepository.saveScannedCard(
            cardCode = "5011367226",
            networkName = "FADHA.NET_40",
            isAutoSubmitted = true
        )
        // Non-submitted card on SPIDER
        app.cardHistoryRepository.saveScannedCard(
            cardCode = "1122334455",
            networkName = "SPIDER. NET_47_4G",
            isAutoSubmitted = false
        )

        // Session 1: FADHA -> default load skips automatic Room migration to prevent cross-provider pollution,
        // while explicit allowRoomAutoMigration=true migrates matching provider once and emits LAST_CARD_ROOM_FALLBACK_FOUND
        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 201L,
            rawSsid = "FADHAA.NeT-60 5G",
            rawBssid = "AA:BB:CC:11:22:33",
            isCaptive = true,
            isValidated = false
        )
        val defaultLoad = LastCardByProviderStore.loadLastCardForQuickMenu(app)
        assertNull(defaultLoad.card)

        val firstLoad = LastCardByProviderStore.loadLastCardForQuickMenu(
            context = app,
            allowRoomAutoMigration = true
        )
        assertEquals("5011367226", firstLoad.card?.code)
        assertEquals(LastCardReadSource.ROOM_MIGRATION, firstLoad.readSource)

        val diag = LastCardDiagnosticStore.getInstance(app)
        assertTrue(
            diag.events.value.any { it.eventType == LastCardDiagnosticEventType.LAST_CARD_ROOM_FALLBACK_FOUND }
        )

        // Session 2: provider switches to SPIDER -> fresh read shows no card
        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 202L,
            rawSsid = "SPIDER. NET_47_4G",
            rawBssid = "AA:BB:CC:11:22:44",
            isCaptive = true,
            isValidated = false
        )
        val secondLoad = LastCardByProviderStore.loadLastCardForQuickMenu(
            context = app,
            allowRoomAutoMigration = true
        )
        assertNull(secondLoad.card)
        assertEquals("SPIDER", secondLoad.identity.providerKey)

        // Back to FADHA -> reads directly from SharedPreferences now
        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 203L,
            rawSsid = "FADHA.NET_41 5G",
            rawBssid = "AA:BB:CC:11:22:33",
            isCaptive = true,
            isValidated = false
        )
        val thirdLoad = LastCardByProviderStore.loadLastCardForQuickMenu(app)
        assertEquals("5011367226", thirdLoad.card?.code)
        assertEquals(LastCardReadSource.SHARED_PREFERENCES, thirdLoad.readSource)
    }

    @Test
    fun `12 full card code never appears in LastCardDiagnosticStore snapshot events or export`() = runBlocking {
        val secretCode = "5011367226"
        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 301L,
            rawSsid = "FADHA.NET_41 5G",
            rawBssid = "AA:BB:CC:11:22:33",
            isCaptive = true,
            isValidated = false
        )

        LastCardByProviderStore.saveSuccessfulCardForAttempt(
            context = app,
            fixedSsid = "FADHA.NET_41 5G",
            cardCode = secretCode,
            identitySource = LastCardIdentitySource.NETWORK_SESSION
        )
        LastCardByProviderStore.loadLastCardForQuickMenu(app)

        val diag = LastCardDiagnosticStore.getInstance(app)
        val snap = diag.snapshot.value
        assertEquals("5011••26", snap.maskedCardCode)
        assertEquals("5011••26", snap.lastSaveMaskedCode)
        assertTrue(snap.cardFound)
        assertEquals(LastCardSaveResultStatus.SUCCESS, snap.lastSaveResult)

        val exported = diag.exportSafeSummary()
        assertTrue(exported.contains("5011••26"))
        assertFalse("Full secret card code leaked in export!", exported.contains(secretCode))
        assertFalse(
            "Full secret card code leaked in event fields!",
            diag.events.value.any {
                it.maskedCode.contains(secretCode) ||
                    it.ssid.contains(secretCode) ||
                    (it.reason?.contains(secretCode) == true)
            }
        )
    }

    @Test
    fun `13 portal failure or unconfirmed page never saves last card`() {
        val failedOutcome = PortalBrowserActivity.saveVerifiedSubmissionLastCard(
            context = app,
            wasActuallySubmitted = true,
            isConfirmedStatusPage = true,
            hasPortalError = true,
            submittedCardCode = "5011367226",
            submittedNetworkName = "FADHA.NET_40",
            submittedProviderKey = "FADHA",
            submittedIdentitySource = LastCardIdentitySource.NETWORK_SESSION
        )
        assertNull(failedOutcome)
        assertNull(LastCardByProviderStore.getLastCardByProvider(app, "FADHA"))

        val unconfirmedOutcome = PortalBrowserActivity.saveVerifiedSubmissionLastCard(
            context = app,
            wasActuallySubmitted = true,
            isConfirmedStatusPage = false,
            hasPortalError = false,
            submittedCardCode = "5011367226",
            submittedNetworkName = "FADHA.NET_40",
            submittedProviderKey = "FADHA",
            submittedIdentitySource = LastCardIdentitySource.NETWORK_SESSION
        )
        assertNull(unconfirmedOutcome)
        assertNull(LastCardByProviderStore.getLastCardByProvider(app, "FADHA"))
    }

    @Test
    fun `14 form fill only without actual submit never saves last card`() {
        val fillOnlyOutcome = PortalBrowserActivity.saveVerifiedSubmissionLastCard(
            context = app,
            wasActuallySubmitted = false,
            isConfirmedStatusPage = true,
            hasPortalError = false,
            submittedCardCode = "5011367226",
            submittedNetworkName = "FADHA.NET_40",
            submittedProviderKey = "FADHA",
            submittedIdentitySource = LastCardIdentitySource.NETWORK_SESSION
        )
        assertNull(fillOnlyOutcome)
        assertNull(LastCardByProviderStore.getLastCardByProvider(app, "FADHA"))
    }

    @Test
    fun `15 reading Quick Menu last card never mutates CardDispatchCoordinator state`() = runBlocking {
        CardDispatchCoordinator.updateDetectedNetwork(app, "SPIDER. NET_47_4G")
        CardDispatchCoordinator.setBubbleRunning(true)
        CardDispatchCoordinator.updateSilentLoginState(
            SilentLoginState.Connecting(code = "12345678", networkName = "SPIDER. NET_47_4G")
        )

        LastCardByProviderStore.saveSuccessfulCard(app, "FADHA.NET_40", "5011367226")
        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 401L,
            rawSsid = "FADHA.NET_41 5G",
            rawBssid = "AA:BB:CC:11:22:33",
            isCaptive = true,
            isValidated = false
        )

        val syncLookup = LastCardByProviderStore.readQuickMenuCardSync(app)
        val asyncLookup = LastCardByProviderStore.loadLastCardForQuickMenu(app)

        assertEquals("5011367226", syncLookup.card?.code)
        assertEquals("5011367226", asyncLookup.card?.code)
        // Coordinator remains completely untouched
        assertEquals("SPIDER. NET_47_4G", CardDispatchCoordinator.detectedNetworkName.value)
        assertTrue(CardDispatchCoordinator.isBubbleRunning.value)
        assertTrue(CardDispatchCoordinator.silentLoginState.value is SilentLoginState.Connecting)
    }

    @Test
    fun `16 NetworkSessionRepository changes do not start or stop bubble dispatch state`() {
        CardDispatchCoordinator.updateDetectedNetwork(app, "ORIGINAL_NET")
        CardDispatchCoordinator.setBubbleRunning(false)

        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 501L,
            rawSsid = "FADHA.NET_41 5G",
            rawBssid = "AA:BB:CC:11:22:33",
            isCaptive = true,
            isValidated = false
        )
        NetworkSessionShadowBridge.dispatchCapabilitiesChanged(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 501L,
            rawSsid = "FADHA.NET_41 5G",
            rawBssid = "AA:BB:CC:11:22:33",
            isCaptive = false,
            isValidated = true
        )
        NetworkSessionShadowBridge.dispatchNetworkLost(
            repository = app.networkSessionRepository,
            networkHandle = 501L
        )

        assertFalse(CardDispatchCoordinator.isBubbleRunning.value)
        assertEquals("ORIGINAL_NET", CardDispatchCoordinator.detectedNetworkName.value)
        assertEquals(SilentLoginState.Idle, CardDispatchCoordinator.silentLoginState.value)
    }

    @Test
    fun `17 SPIDER card stays completely independent from FADHA card`() {
        assertTrue(LastCardByProviderStore.saveSuccessfulCard(app, "FADHA.NET_40", "5011367226", time = 1000L))
        assertTrue(LastCardByProviderStore.saveSuccessfulCard(app, "SPIDER. NET_47_4G", "8899776655", time = 2000L))

        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 601L,
            rawSsid = "FADHAA.NeT-60 5G",
            rawBssid = "AA:BB:CC:11:22:33",
            isCaptive = true,
            isValidated = false
        )
        val fadhaRead = LastCardByProviderStore.readQuickMenuCardSync(app)
        assertEquals("5011367226", fadhaRead.card?.code)
        assertEquals("last_card_code_FADHA", fadhaRead.storedKey)

        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 602L,
            rawSsid = "SPIDER. NET_130_4G",
            rawBssid = "AA:BB:CC:11:22:44",
            isCaptive = true,
            isValidated = false
        )
        val spiderRead = LastCardByProviderStore.readQuickMenuCardSync(app)
        assertEquals("8899776655", spiderRead.card?.code)
        assertEquals("last_card_code_SPIDER", spiderRead.storedKey)
    }
}
