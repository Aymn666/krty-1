package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.LastCardByProviderStore
import com.example.data.local.PortalSaveVerificationInput
import com.example.service.NetworkSessionShadowBridge
import com.example.session.NetworkIdentityNormalizer
import com.example.session.diagnostics.LastCardDiagnosticEventType
import com.example.session.diagnostics.LastCardDiagnosticStore
import com.example.session.diagnostics.LastCardIdentitySource
import com.example.session.diagnostics.LastCardSaveRejectedReason
import com.example.session.diagnostics.LastCardSaveResultStatus
import com.example.session.diagnostics.LastCardSuccessEvidence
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
class LastCardIsolationAndVerificationTest {

    private lateinit var app: KartiApplication

    @Before
    fun setUp() = runBlocking {
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences(LastCardByProviderStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .putInt(LastCardByProviderStore.KEY_SCHEMA_VERSION, LastCardByProviderStore.CURRENT_SCHEMA_VERSION)
            .commit()
        app.getSharedPreferences(LastCardDiagnosticStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        LastCardByProviderStore.resetForTesting()
        LastCardDiagnosticStore.resetInstanceForTesting()
        app.networkSessionRepository.reset()
        app.cardHistoryRepository.clearAll()
        app.settingsDataStore.setLastNetworkName("")
    }

    @Test
    fun `01 FADHA NET 41 with portal c net login saves under last_card_code_FADHA`() {
        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 1101L,
            rawSsid = "FADHA.NET_41",
            rawBssid = "AA:BB:CC:11:22:01",
            portalUrl = "http://c.net/login",
            isCaptive = true,
            isValidated = false
        )

        val outcome = PortalBrowserActivity.saveVerifiedSubmissionLastCard(
            context = app,
            wasActuallySubmitted = true,
            isConfirmedStatusPage = true,
            hasPortalError = false,
            submittedCardCode = "6723836894",
            submittedNetworkName = "FADHA.NET_41",
            submittedProviderKey = "FADHA",
            submittedIdentitySource = LastCardIdentitySource.NETWORK_SESSION,
            pageUrl = "http://c.net/status",
            attemptId = "att_fadha_1",
            explicitVerificationInput = PortalSaveVerificationInput(
                wasActuallySubmitted = true,
                pageUrl = "http://c.net/status",
                hasLoginInput = false,
                bodyText = "مرحباً بك - الرصيد المتبقي 4.48 جيجا",
                hasLogoutControl = true,
                hasBalanceKeywords = true,
                balanceText = "4.48 جيجا",
                isKnownSuccessUrl = true
            )
        )

        assertNotNull(outcome)
        assertTrue(outcome!!.saved)
        assertEquals("FADHA", outcome.providerKey)
        assertEquals("last_card_code_FADHA", outcome.storedKey)
        assertEquals("6723836894", LastCardByProviderStore.getLastCardByProvider(app, "FADHA")?.code)
    }

    @Test
    fun `02 SPIDER NET 47 5G with portal c net index html never reads last_card_code_FADHA`() {
        assertTrue(LastCardByProviderStore.saveSuccessfulCard(app, "FADHA.NET_41", "6723836894"))

        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 1102L,
            rawSsid = "SPIDER. NET_47_5G",
            rawBssid = "AA:BB:CC:11:22:02",
            portalUrl = "http://c.net/index.html",
            isCaptive = true,
            isValidated = false
        )

        val lookup = LastCardByProviderStore.readQuickMenuCardSync(app)
        assertNull(lookup.card)
        assertEquals("SPIDER", lookup.identity.providerKey)
        assertEquals("last_card_code_SPIDER", lookup.storedKey)
        assertFalse(lookup.hasStoredKey)
        assertEquals("c.net", lookup.identity.portalHostEvidence)
        assertFalse(lookup.identity.wasPortalHostUsedAsProvider)
    }

    @Test
    fun `03 shared portalHost c net across FADHA and SPIDER never shares last card or produces providerKey`() {
        assertEquals("", NetworkIdentityNormalizer.providerKey("http://c.net/login"))
        assertEquals("", NetworkIdentityNormalizer.providerKey("http://c.net/index.html"))
        assertEquals("", NetworkIdentityNormalizer.providerKey("c.net"))
        assertEquals("", NetworkIdentityNormalizer.cleanSsid("http://c.net/index.html"))
        assertEquals("c.net", NetworkIdentityNormalizer.extractPortalHostForEvidence("http://c.net/index.html"))

        val badUrlSave = LastCardByProviderStore.saveSuccessfulCardForAttempt(
            context = app,
            fixedSsid = "http://c.net/index.html",
            fixedProviderKey = "c.net",
            cardCode = "6723836894"
        )
        assertFalse(badUrlSave.saved)
        assertEquals(LastCardSaveRejectedReason.NO_TRUSTED_SSID, badUrlSave.rejectedReason)
        assertNull(LastCardByProviderStore.getLastCardByProvider(app, "c.net"))
    }

    @Test
    fun `04 page at index html containing login input or login prompt never saves`() {
        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 1104L,
            rawSsid = "SPIDER. NET_47_5G",
            rawBssid = "AA:BB:CC:11:22:02",
            portalUrl = "http://c.net/login",
            isCaptive = true,
            isValidated = false
        )

        val withInputOutcome = PortalBrowserActivity.saveVerifiedSubmissionLastCard(
            context = app,
            wasActuallySubmitted = true,
            isConfirmedStatusPage = true,
            hasPortalError = false,
            submittedCardCode = "6723836894",
            submittedNetworkName = "SPIDER. NET_47_5G",
            submittedProviderKey = "SPIDER",
            submittedIdentitySource = LastCardIdentitySource.NETWORK_SESSION,
            pageUrl = "http://c.net/index.html",
            explicitVerificationInput = PortalSaveVerificationInput(
                wasActuallySubmitted = true,
                pageUrl = "http://c.net/index.html",
                hasLoginInput = true,
                bodyText = "أدخل رقم الكرت هنا ثم اضغط دخول الإنترنت",
                hasLogoutControl = false
            )
        )
        assertNull(withInputOutcome)
        assertNull(LastCardByProviderStore.getLastCardByProvider(app, "SPIDER"))

        val withPromptTextNoInputTag = LastCardByProviderStore.evaluatePortalLoginSuccessForSave(
            PortalSaveVerificationInput(
                wasActuallySubmitted = true,
                pageUrl = "http://c.net/index.html",
                hasLoginInput = false,
                bodyText = "شبكة سبيدر - أدخل رقم الكرت هنا - دخول الإنترنت",
                hasLogoutControl = false
            )
        )
        assertFalse(withPromptTextNoInputTag.shouldSave)
        assertEquals(LastCardSaveRejectedReason.LOGIN_INPUT_STILL_VISIBLE, withPromptTextNoInputTag.rejectedReason)

        val urlShiftOnly = LastCardByProviderStore.evaluatePortalLoginSuccessForSave(
            PortalSaveVerificationInput(
                wasActuallySubmitted = true,
                pageUrl = "http://c.net/index.html",
                hasLoginInput = false,
                bodyText = "مرحبا بكم في الشبكة",
                hasLogoutControl = false,
                hasBalanceKeywords = false,
                isKnownSuccessUrl = false,
                hasVerifiedInternetAccess = false
            )
        )
        assertFalse(urlShiftOnly.shouldSave)
        assertEquals(LastCardSaveRejectedReason.NO_SUCCESS_EVIDENCE, urlShiftOnly.rejectedReason)
    }

    @Test
    fun `05 error messages user not found or invalid card prevent saving`() {
        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 1105L,
            rawSsid = "SPIDER. NET_47_4G",
            rawBssid = "AA:BB:CC:11:22:02",
            portalUrl = "http://c.net/index.html",
            isCaptive = true,
            isValidated = false
        )

        val notFoundDecision = LastCardByProviderStore.evaluatePortalLoginSuccessForSave(
            PortalSaveVerificationInput(
                wasActuallySubmitted = true,
                pageUrl = "http://c.net/index.html",
                hasLoginInput = false,
                bodyText = "المستخدم غير موجود",
                hasLogoutControl = false
            )
        )
        assertFalse(notFoundDecision.shouldSave)
        assertEquals(LastCardSaveRejectedReason.PORTAL_ERROR_DETECTED, notFoundDecision.rejectedReason)

        val invalidCardOutcome = PortalBrowserActivity.saveVerifiedSubmissionLastCard(
            context = app,
            wasActuallySubmitted = true,
            isConfirmedStatusPage = true,
            hasPortalError = false,
            submittedCardCode = "1234567890",
            submittedNetworkName = "SPIDER. NET_47_4G",
            submittedProviderKey = "SPIDER",
            submittedIdentitySource = LastCardIdentitySource.NETWORK_SESSION,
            pageUrl = "http://c.net/index.html",
            explicitVerificationInput = PortalSaveVerificationInput(
                wasActuallySubmitted = true,
                pageUrl = "http://c.net/index.html",
                hasLoginInput = true,
                errorMessage = "الكرت غير صحيح"
            )
        )
        assertNull(invalidCardOutcome)
        assertNull(LastCardByProviderStore.getLastCardByProvider(app, "SPIDER"))
        assertEquals(
            LastCardSaveRejectedReason.PORTAL_ERROR_DETECTED,
            LastCardDiagnosticStore.getInstance(app).snapshot.value.lastSaveRejectedReason
        )
    }

    @Test
    fun `06 verified login on SPIDER saves under last_card_code_SPIDER and preserves FADHA`() {
        assertTrue(LastCardByProviderStore.saveSuccessfulCard(app, "FADHA.NET_41", "6723836894", time = 1000L))

        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 1106L,
            rawSsid = "SPIDER. NET_47_5G",
            rawBssid = "AA:BB:CC:11:22:02",
            portalUrl = "http://c.net/index.html",
            isCaptive = true,
            isValidated = false
        )

        val spiderOutcome = PortalBrowserActivity.saveVerifiedSubmissionLastCard(
            context = app,
            wasActuallySubmitted = true,
            isConfirmedStatusPage = true,
            hasPortalError = false,
            submittedCardCode = "9988776655",
            submittedNetworkName = "SPIDER. NET_47_5G",
            submittedProviderKey = "SPIDER",
            submittedIdentitySource = LastCardIdentitySource.NETWORK_SESSION,
            pageUrl = "http://c.net/status",
            explicitVerificationInput = PortalSaveVerificationInput(
                wasActuallySubmitted = true,
                pageUrl = "http://c.net/status",
                hasLoginInput = false,
                hasLogoutControl = true,
                balanceText = "2.00 جيجا"
            )
        )

        assertNotNull(spiderOutcome)
        assertTrue(spiderOutcome!!.saved)
        assertEquals("last_card_code_SPIDER", spiderOutcome.storedKey)
        assertEquals("9988776655", LastCardByProviderStore.getLastCardByProvider(app, "SPIDER")?.code)
        assertEquals("6723836894", LastCardByProviderStore.getLastCardByProvider(app, "FADHA")?.code)
    }

    @Test
    fun `07 verified login on FADHA saves under last_card_code_FADHA and preserves SPIDER`() {
        assertTrue(LastCardByProviderStore.saveSuccessfulCard(app, "SPIDER. NET_47_4G", "9988776655", time = 1000L))

        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 1107L,
            rawSsid = "FADHAA.NeT-60 5G",
            rawBssid = "AA:BB:CC:11:22:01",
            portalUrl = "http://c.net/login",
            isCaptive = true,
            isValidated = false
        )

        val fadhaOutcome = LastCardByProviderStore.saveSuccessfulCardForAttempt(
            context = app,
            fixedSsid = "FADHAA.NeT-60 5G",
            fixedProviderKey = "FADHA",
            cardCode = "5011367226",
            identitySource = LastCardIdentitySource.NETWORK_SESSION,
            time = 2000L,
            portalUrlEvidence = "http://c.net/status",
            successEvidence = LastCardSuccessEvidence.BALANCE_DATA
        )

        assertTrue(fadhaOutcome.saved)
        assertEquals("last_card_code_FADHA", fadhaOutcome.storedKey)
        assertEquals("5011367226", LastCardByProviderStore.getLastCardByProvider(app, "FADHA")?.code)
        assertEquals("9988776655", LastCardByProviderStore.getLastCardByProvider(app, "SPIDER")?.code)
    }

    @Test
    fun `08 one time schema cleanup clears polluted SharedPreferences keys once without touching Room history`() = runBlocking {
        // Seed Room record that MUST remain intact
        app.cardHistoryRepository.saveScannedCard(
            cardCode = "5011367226",
            networkName = "FADHA.NET_41",
            isAutoSubmitted = true
        )

        // Simulate legacy un-migrated pre-isolation polluted SharedPreferences
        val prefs = app.getSharedPreferences(LastCardByProviderStore.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .clear()
            .putInt(LastCardByProviderStore.KEY_SCHEMA_VERSION, 1)
            .putBoolean("floating_bubble_enabled", true)
            .putString("last_card_code_SPIDER", "6723836894")
            .putString("last_card_ssid_SPIDER", "SPIDER. NET_47_4G")
            .putLong("last_card_time_SPIDER", 1_700_000_000_000L)
            .putString("last_card_code_FADHA", "6723836894")
            .commit()

        val firstRunMigrated = LastCardByProviderStore.ensureSchemaMigrated(app)
        assertTrue(firstRunMigrated)
        assertFalse(prefs.contains("last_card_code_SPIDER"))
        assertFalse(prefs.contains("last_card_ssid_SPIDER"))
        assertFalse(prefs.contains("last_card_time_SPIDER"))
        assertFalse(prefs.contains("last_card_code_FADHA"))
        // Unrelated prefs and Room history remain intact!
        assertTrue(prefs.getBoolean("floating_bubble_enabled", false))
        assertEquals(
            LastCardByProviderStore.CURRENT_SCHEMA_VERSION,
            prefs.getInt(LastCardByProviderStore.KEY_SCHEMA_VERSION, 0)
        )
        assertEquals(1, app.cardHistoryRepository.getSubmittedCardsOrdered().size)

        val diag = LastCardDiagnosticStore.getInstance(app)
        assertTrue(
            diag.events.value.any {
                it.eventType == LastCardDiagnosticEventType.LAST_CARD_CACHE_CLEARED_FOR_PROVIDER_ISOLATION_FIX
            }
        )

        // Second run must be a no-op and must not wipe newly saved cards
        assertTrue(LastCardByProviderStore.saveSuccessfulCard(app, "SPIDER. NET_47_5G", "1122334455"))
        assertFalse(LastCardByProviderStore.ensureSchemaMigrated(app))
        assertEquals("1122334455", LastCardByProviderStore.getLastCardByProvider(app, "SPIDER")?.code)
    }

    @Test
    fun `09 duplicate save calls for same confirmed attempt emit SAVE_SUCCESS only once`() {
        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 1109L,
            rawSsid = "SPIDER. NET_47_5G",
            rawBssid = "AA:BB:CC:11:22:02",
            portalUrl = "http://c.net/index.html",
            isCaptive = true,
            isValidated = false
        )

        val first = LastCardByProviderStore.saveSuccessfulCardForAttempt(
            context = app,
            fixedSsid = "SPIDER. NET_47_5G",
            fixedProviderKey = "SPIDER",
            cardCode = "9988776655",
            identitySource = LastCardIdentitySource.NETWORK_SESSION,
            time = 10_000L,
            attemptId = "attempt_1",
            portalUrlEvidence = "http://c.net/status",
            successEvidence = LastCardSuccessEvidence.LOGOUT_CONTROL
        )
        val duplicateSync = LastCardByProviderStore.saveSuccessfulCard(
            context = app,
            ssid = "SPIDER. NET_47_5G",
            cardCode = "9988776655",
            time = 10_150L
        )
        val duplicateAsync = LastCardByProviderStore.saveSuccessfulCardForAttempt(
            context = app,
            fixedSsid = "SPIDER. NET_47_5G",
            fixedProviderKey = "SPIDER",
            cardCode = "9988776655",
            identitySource = LastCardIdentitySource.LEGACY_FALLBACK,
            time = 10_300L,
            attemptId = "attempt_1",
            successEvidence = LastCardSuccessEvidence.STATUS_PAGE
        )

        assertTrue(first.saved)
        assertFalse(duplicateSync)
        assertEquals(LastCardSaveResultStatus.SKIPPED, duplicateAsync.status)
        assertEquals(LastCardSaveRejectedReason.DUPLICATE_SAVE_SUPPRESSED, duplicateAsync.rejectedReason)

        val diag = LastCardDiagnosticStore.getInstance(app)
        val successCount = diag.events.value.count {
            it.eventType == LastCardDiagnosticEventType.LAST_CARD_SAVE_SUCCESS
        }
        assertEquals(1, successCount)
    }

    @Test
    fun `10 diagnostics expose isolation evidence fields without exposing full card code`() {
        val secretCard = "6723836894"
        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 1110L,
            rawSsid = "SPIDER. NET_47_5G",
            rawBssid = "AA:BB:CC:11:22:02",
            portalUrl = "http://c.net/status",
            isCaptive = true,
            isValidated = false
        )

        LastCardByProviderStore.saveSuccessfulCardForAttempt(
            context = app,
            fixedSsid = "SPIDER. NET_47_5G",
            fixedProviderKey = "SPIDER",
            cardCode = secretCard,
            identitySource = LastCardIdentitySource.NETWORK_SESSION,
            portalUrlEvidence = "http://c.net/status",
            successEvidence = LastCardSuccessEvidence.LOGOUT_CONTROL
        )
        LastCardByProviderStore.readQuickMenuCardSync(app)

        val diag = LastCardDiagnosticStore.getInstance(app)
        val snap = diag.snapshot.value
        assertEquals("SPIDER", snap.networkSessionProviderKey)
        assertEquals("SPIDER", snap.storageProviderKey)
        assertEquals("c.net", snap.portalHostEvidence)
        assertFalse(snap.wasPortalHostUsedAsProvider)
        assertEquals(LastCardSuccessEvidence.LOGOUT_CONTROL, snap.successEvidence)
        assertEquals("6723••94", snap.maskedCardCode)

        val summary = diag.exportSafeSummary()
        assertTrue(summary.contains("Was portalHost used as provider?=لا"))
        assertTrue(summary.contains("portalHost for evidence only=c.net"))
        assertTrue(summary.contains("Success evidence=LOGOUT_CONTROL"))
        assertTrue(summary.contains("6723••94"))
        assertFalse("Secret card code leaked!", summary.contains(secretCard))
    }
}
