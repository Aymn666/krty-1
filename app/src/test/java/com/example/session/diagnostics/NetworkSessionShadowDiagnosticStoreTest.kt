package com.example.session.diagnostics

import androidx.test.core.app.ApplicationProvider
import com.example.KartiApplication
import com.example.service.CardDispatchCoordinator
import com.example.service.NetworkSessionShadowBridge
import com.example.session.NetworkDiscoverySource
import com.example.session.NetworkSession
import com.example.session.NetworkSessionRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NetworkSessionShadowDiagnosticStoreTest {

    private lateinit var app: KartiApplication

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext<KartiApplication>()
        app.networkSessionRepository.reset()
        app.shadowDiagnosticStore.clear()
        CardDispatchCoordinator.updateDetectedNetwork(app, "")
    }

    private fun createIsolatedStore(nowProvider: () -> Long = { TimeUnit.HOURS.toMillis(48) }): NetworkSessionShadowDiagnosticStore {
        return NetworkSessionShadowDiagnosticStore(
            timeProvider = nowProvider
        )
    }

    private fun sampleEvent(
        timestamp: Long,
        index: Int,
        type: ShadowDiagnosticEventType = ShadowDiagnosticEventType.CAPABILITIES_CHANGED
    ): NetworkSessionShadowDiagnosticEvent = NetworkSessionShadowDiagnosticEvent(
        timestamp = timestamp,
        eventType = type,
        shortSessionId = "s$index",
        networkHandle = 1000L + index,
        ssid = "NET_$index",
        providerKey = "NET",
        isWifiConnected = true,
        isSsidMissing = false,
        isCaptive = true,
        isValidated = false,
        discoverySource = NetworkDiscoverySource.NETWORK_CALLBACK,
        sessionChanged = false
    )

    @Test
    fun `retains last 100 events and drops first while keeping order when 101 events are recorded`() {
        val fixedNow = TimeUnit.HOURS.toMillis(48)
        val store = createIsolatedStore { fixedNow }

        for (i in 1..101) {
            store.recordEvent(sampleEvent(timestamp = fixedNow + i, index = i))
        }

        val current = store.events.value
        assertEquals(100, current.size)
        assertFalse(current.any { it.networkHandle == 1001L })
        assertEquals((2..101).map { 1000L + it }, current.map { it.networkHandle })
    }

    @Test
    fun `clear removes all events`() {
        val fixedNow = TimeUnit.HOURS.toMillis(48)
        val store = createIsolatedStore { fixedNow }
        store.recordEvent(sampleEvent(timestamp = fixedNow, index = 1))
        assertEquals(1, store.events.value.size)

        store.clear()

        assertTrue(store.events.value.isEmpty())
        assertTrue(store.exportSafeSummary().contains("لا توجد أحداث شبكة مسجلة بعد"))
    }

    @Test
    fun `deletes events older than 24 hours`() {
        var now = TimeUnit.HOURS.toMillis(48)
        val store = createIsolatedStore { now }

        store.recordEvent(sampleEvent(timestamp = now - TimeUnit.HOURS.toMillis(25), index = 1))
        assertTrue(store.events.value.isEmpty())

        store.recordEvent(sampleEvent(timestamp = now, index = 2))
        assertEquals(1, store.events.value.size)

        now += TimeUnit.HOURS.toMillis(24) + 1L
        val afterPrune = store.pruneExpired()
        assertTrue(afterPrune.isEmpty())
    }

    @Test
    fun `report never contains cardCode cookies url query parameters or full BSSID`() {
        val fixedNow = TimeUnit.HOURS.toMillis(48)
        val store = createIsolatedStore { fixedNow }
        val secretVoucher = "9988776655"
        val secretCookie = "session_id=abc123xyz"
        val secretUrl = "http://10.0.0.1/login?username=$secretVoucher&dst=https://example.com"
        val fullBssid = "AA:BB:CC:DD:EE:FF"

        store.recordEvent(
            NetworkSessionShadowDiagnosticEvent(
                timestamp = fixedNow,
                eventType = ShadowDiagnosticEventType.CAPABILITIES_CHANGED,
                shortSessionId = "a31f82",
                networkHandle = 928374L,
                ssid = "FADHA.NET_40",
                providerKey = "FADHA",
                isWifiConnected = true,
                isSsidMissing = false,
                isCaptive = true,
                isValidated = false,
                discoverySource = NetworkDiscoverySource.NETWORK_CALLBACK,
                sessionChanged = false,
                maskedBssid = fullBssid,
                ignoreReason = "Cookie: $secretCookie $secretUrl code=$secretVoucher"
            )
        )

        val currentSession = NetworkSession(
            sessionId = "a31f829911",
            ssid = "FADHA.NET_40",
            bssid = fullBssid,
            providerKey = "FADHA",
            networkHandle = 928374L,
            portalUrl = secretUrl,
            gatewayHost = "10.0.0.1",
            isWifiConnected = true,
            isCaptive = true,
            isValidated = false,
            discoverySource = NetworkDiscoverySource.NETWORK_CALLBACK,
            startedAt = fixedNow,
            lastUpdatedAt = fixedNow
        )

        val report = store.exportSafeSummary(currentSession = currentSession)

        assertFalse(report.contains(secretVoucher))
        assertFalse(report.contains("abc123xyz"))
        assertFalse(report.contains("?username="))
        assertFalse(report.contains(fullBssid, ignoreCase = true))
        assertTrue(report.contains("aa:bb:••:••:ee:ff"))
        assertTrue(report.contains("providerKey=FADHA"))
        assertTrue(report.contains("isWifiConnected=true"))
        assertTrue(report.contains("sessionId=a31f82"))
        assertTrue(report.contains("networkHandle=928374"))
    }

    @Test
    fun `stale onLost records STALE_LOST_IGNORED without clearing active session`() {
        val repo = NetworkSessionRepository()
        val store = createIsolatedStore()

        val active = NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = repo,
            isWifiTransport = true,
            networkHandle = 5002L,
            rawSsid = "FADHA.NET_40",
            rawBssid = "11:22:33:44:55:66",
            isCaptive = true,
            isValidated = false,
            diagnosticStore = store
        )!!

        val afterStale = NetworkSessionShadowBridge.dispatchNetworkLost(
            repository = repo,
            networkHandle = 4999L,
            diagnosticStore = store
        )

        assertTrue(afterStale.isWifiConnected)
        assertEquals(active.sessionId, afterStale.sessionId)
        val staleEvent = store.events.value.last()
        assertEquals(ShadowDiagnosticEventType.STALE_LOST_IGNORED, staleEvent.eventType)
        assertEquals("stale_network_handle", staleEvent.ignoreReason)
    }

    @Test
    fun `BSSID change alone records SESSION_PRESERVED with masked BSSID`() {
        val repo = NetworkSessionRepository()
        val store = createIsolatedStore()

        val first = NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = repo,
            isWifiTransport = true,
            networkHandle = 6001L,
            rawSsid = "FADHA.NET_40",
            rawBssid = "11:22:33:44:55:66",
            isCaptive = true,
            isValidated = false,
            diagnosticStore = store
        )!!

        val roamed = NetworkSessionShadowBridge.dispatchCapabilitiesChanged(
            repository = repo,
            isWifiTransport = true,
            networkHandle = 6001L,
            rawSsid = "FADHA.NET_40",
            rawBssid = "11:22:33:44:55:99",
            isCaptive = true,
            isValidated = false,
            diagnosticStore = store
        )!!

        assertEquals(first.sessionId, roamed.sessionId)
        val events = store.events.value
        assertTrue(events.any { it.eventType == ShadowDiagnosticEventType.SESSION_PRESERVED })
        val preserved = events.last { it.eventType == ShadowDiagnosticEventType.SESSION_PRESERVED }
        assertEquals("11:22:••:••:55:99", preserved.maskedBssid)
        assertFalse(preserved.sessionChanged)
    }

    @Test
    fun `networkHandle change records SESSION_ROTATED`() {
        val repo = NetworkSessionRepository()
        val store = createIsolatedStore()

        val first = NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = repo,
            isWifiTransport = true,
            networkHandle = 7001L,
            rawSsid = "FADHA.NET_40",
            rawBssid = null,
            isCaptive = true,
            isValidated = false,
            diagnosticStore = store
        )!!

        val second = NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = repo,
            isWifiTransport = true,
            networkHandle = 7002L,
            rawSsid = "#__FADHAA.NET_16",
            rawBssid = null,
            isCaptive = true,
            isValidated = false,
            diagnosticStore = store
        )!!

        assertNotEquals(first.sessionId, second.sessionId)
        val rotatedEvents = store.events.value.filter {
            it.eventType == ShadowDiagnosticEventType.SESSION_ROTATED
        }
        assertEquals(2, rotatedEvents.size)
        assertEquals("#__FADHAA.NET_16", rotatedEvents.last().ssid)
        assertEquals("FADHA", rotatedEvents.last().providerKey)
    }

    @Test
    fun `temporary blank SSID or unknown ssid on same handle never clears trusted SSID`() {
        val repo = NetworkSessionRepository()
        val store = createIsolatedStore()

        val initial = NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = repo,
            isWifiTransport = true,
            networkHandle = 8001L,
            rawSsid = "FADHA.NET_40",
            rawBssid = null,
            isCaptive = true,
            isValidated = false,
            diagnosticStore = store
        )!!

        val afterBlank = NetworkSessionShadowBridge.dispatchCapabilitiesChanged(
            repository = repo,
            isWifiTransport = true,
            networkHandle = 8001L,
            rawSsid = "",
            rawBssid = null,
            isCaptive = true,
            isValidated = false,
            diagnosticStore = store
        )!!
        assertEquals(initial.sessionId, afterBlank.sessionId)
        assertEquals("FADHA.NET_40", afterBlank.ssid)

        val afterUnknown = NetworkSessionShadowBridge.dispatchCapabilitiesChanged(
            repository = repo,
            isWifiTransport = true,
            networkHandle = 8001L,
            rawSsid = "<unknown ssid>",
            rawBssid = null,
            isCaptive = false,
            isValidated = true,
            diagnosticStore = store
        )!!
        assertEquals(initial.sessionId, afterUnknown.sessionId)
        assertEquals("FADHA.NET_40", afterUnknown.ssid)
        assertTrue(afterUnknown.isValidated)
    }

    @Test
    fun `diagnostic store and bridge never modify CardDispatchCoordinator state`() {
        CardDispatchCoordinator.updateDetectedNetwork(app, "PRODUCTION_SSID_1")
        val beforeName = CardDispatchCoordinator.detectedNetworkName.value
        val beforeBubble = CardDispatchCoordinator.isBubbleRunning.value

        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 9101L,
            rawSsid = "FADHA.NET_40",
            rawBssid = "11:22:33:44:55:66",
            isCaptive = true,
            isValidated = false,
            diagnosticStore = app.shadowDiagnosticStore
        )
        NetworkSessionShadowBridge.dispatchCapabilitiesChanged(
            repository = app.networkSessionRepository,
            isWifiTransport = true,
            networkHandle = 9101L,
            rawSsid = "FADHA.NET_40",
            rawBssid = "11:22:33:44:55:66",
            isCaptive = true,
            isValidated = false,
            diagnosticStore = app.shadowDiagnosticStore
        )

        val report = app.shadowDiagnosticStore.exportSafeSummary(app.networkSessionRepository.currentSession.value)
        assertTrue(report.contains("AVAILABLE"))
        assertTrue(report.contains("CAPABILITIES_CHANGED"))
        assertTrue(report.contains("SESSION_ROTATED"))
        assertTrue(report.contains("providerKey=FADHA"))
        assertTrue(report.contains("isWifiConnected=true"))

        assertEquals(beforeName, CardDispatchCoordinator.detectedNetworkName.value)
        assertEquals(beforeBubble, CardDispatchCoordinator.isBubbleRunning.value)
    }

    @Test
    fun `suppresses identical consecutive events while keeping distinct updates`() {
        val fixedNow = TimeUnit.HOURS.toMillis(48)
        val store = createIsolatedStore { fixedNow }

        val event = sampleEvent(timestamp = fixedNow, index = 1)
        assertTrue(store.recordEvent(event) != null)
        assertEquals(null, store.recordEvent(event.copy(timestamp = fixedNow + 50L)))
        assertEquals(1, store.events.value.size)

        assertTrue(store.recordEvent(sampleEvent(timestamp = fixedNow + 100L, index = 2)) != null)
        assertEquals(2, store.events.value.size)
    }
}
