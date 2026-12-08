package com.example.session

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.example.KartiApplication
import com.example.service.CardDispatchCoordinator
import com.example.service.NetworkSessionShadowBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NetworkSessionShadowModeIntegrationTest {

    private lateinit var app: KartiApplication
    private lateinit var repo: NetworkSessionRepository

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext<KartiApplication>()
        repo = app.networkSessionRepository
        repo.reset()
        CardDispatchCoordinator.updateDetectedNetwork(app, "")
    }

    @Test
    fun `same NetworkSessionRepository instance is shared across KartiApplication and shadow bridge`() {
        val contextWrapper = ContextWrapper(app)
        val resolvedFromApp = NetworkSessionShadowBridge.resolveRepositoryOrNull(app)
        val resolvedFromWrapper = NetworkSessionShadowBridge.resolveRepositoryOrNull(contextWrapper)

        assertSame(repo, resolvedFromApp)
        assertSame(repo, resolvedFromWrapper)

        // Unexpected non-KartiApplication context must safely return null instead of creating a silent repo
        val foreignContext = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
        }
        val logs = mutableListOf<String>()
        assertNull(NetworkSessionShadowBridge.resolveRepositoryOrNull(foreignContext) { logs.add(it) })
        assertTrue(logs.any { it.contains("shadow_skipped") && it.contains("unexpected_context") })
    }

    @Test
    fun `trusted wifi event creates connected session with network callback source`() {
        val logs = mutableListOf<String>()
        val session = NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = repo,
            isWifiTransport = true,
            networkHandle = 1001L,
            rawSsid = "\"FADHA.NET_40\"",
            rawBssid = "AA:BB:CC:11:22:33",
            isCaptive = false,
            isValidated = false,
            portalUrl = "http://10.0.0.1/login?dst=http://example.com",
            gatewayHost = "10.0.0.1",
            logger = { logs.add(it) }
        )

        assertNotNull(session)
        assertSame(session, repo.currentSession.value)
        assertTrue(session!!.isWifiConnected)
        assertEquals("FADHA.NET_40", session.ssid)
        assertEquals("FADHA", session.providerKey)
        assertEquals("aa:bb:cc:11:22:33", session.bssid)
        assertEquals(1001L, session.networkHandle)
        assertEquals(NetworkDiscoverySource.NETWORK_CALLBACK, session.discoverySource)
        assertTrue(logs.any { it.contains("available") && it.contains("session_rotated") })
        assertTrue(logs.none { it.contains("aa:bb:cc:11:22:33", ignoreCase = true) })
    }

    @Test
    fun `capabilities update on same networkHandle and SSID preserves sessionId`() {
        val first = NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = repo,
            isWifiTransport = true,
            networkHandle = 2002L,
            rawSsid = "FADHA.NET_40",
            rawBssid = "11:22:33:44:55:66",
            isCaptive = false,
            isValidated = false
        )!!

        val updated = NetworkSessionShadowBridge.dispatchCapabilitiesChanged(
            repository = repo,
            isWifiTransport = true,
            networkHandle = 2002L,
            rawSsid = "FADHA.NET_40",
            rawBssid = "11:22:33:44:55:66",
            isCaptive = true,
            isValidated = false
        )!!

        assertEquals(first.sessionId, updated.sessionId)
        assertEquals(first.startedAt, updated.startedAt)
        assertTrue(updated.isCaptive)
        assertFalse(updated.isValidated)
    }

    @Test
    fun `BSSID change alone preserves sessionId and startedAt`() {
        val first = NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = repo,
            isWifiTransport = true,
            networkHandle = 3003L,
            rawSsid = "FADHA.NET_40",
            rawBssid = "11:22:33:44:55:66",
            isCaptive = true,
            isValidated = false
        )!!

        val roamed = NetworkSessionShadowBridge.dispatchCapabilitiesChanged(
            repository = repo,
            isWifiTransport = true,
            networkHandle = 3003L,
            rawSsid = "FADHA.NET_40",
            rawBssid = "11:22:33:44:55:99",
            isCaptive = false,
            isValidated = true
        )!!

        assertEquals(first.sessionId, roamed.sessionId)
        assertEquals(first.startedAt, roamed.startedAt)
        assertEquals("11:22:33:44:55:99", roamed.bssid)
        assertTrue(roamed.isValidated)
    }

    @Test
    fun `networkHandle change allocates new sessionId`() {
        val first = NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = repo,
            isWifiTransport = true,
            networkHandle = 4001L,
            rawSsid = "FADHA.NET_40",
            rawBssid = "11:22:33:44:55:66",
            isCaptive = true,
            isValidated = false
        )!!

        val second = NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = repo,
            isWifiTransport = true,
            networkHandle = 4002L,
            rawSsid = "FADHA.NET_40",
            rawBssid = "11:22:33:44:55:66",
            isCaptive = true,
            isValidated = false
        )!!

        assertNotEquals(first.sessionId, second.sessionId)
        assertEquals(4002L, second.networkHandle)
    }

    @Test
    fun `trusted SSID change to another SSID allocates new sessionId`() {
        val first = NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = repo,
            isWifiTransport = true,
            networkHandle = 5001L,
            rawSsid = "FADHA.NET_40",
            rawBssid = null,
            isCaptive = true,
            isValidated = false
        )!!

        val switched = NetworkSessionShadowBridge.dispatchCapabilitiesChanged(
            repository = repo,
            isWifiTransport = true,
            networkHandle = 5001L,
            rawSsid = "#__FADHAA.NET_16",
            rawBssid = null,
            isCaptive = true,
            isValidated = false
        )!!

        assertNotEquals(first.sessionId, switched.sessionId)
        assertEquals("#__FADHAA.NET_16", switched.ssid)
        assertEquals("FADHA", switched.providerKey)
    }

    @Test
    fun `matching onLost clears session and removes old SSID`() {
        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = repo,
            isWifiTransport = true,
            networkHandle = 6001L,
            rawSsid = "FADHA.NET_40",
            rawBssid = "AA:BB:CC:DD:EE:FF",
            isCaptive = true,
            isValidated = false,
            portalUrl = "http://10.0.0.1/login",
            gatewayHost = "10.0.0.1"
        )

        val logs = mutableListOf<String>()
        val afterLost = NetworkSessionShadowBridge.dispatchNetworkLost(
            repository = repo,
            networkHandle = 6001L,
            logger = { logs.add(it) }
        )

        assertFalse(afterLost.isWifiConnected)
        assertFalse(afterLost.hasActiveSession)
        assertEquals("", afterLost.ssid)
        assertEquals("", afterLost.providerKey)
        assertNull(afterLost.bssid)
        assertNull(afterLost.portalUrl)
        assertNull(afterLost.gatewayHost)
        assertEquals(NetworkSession.NO_NETWORK_HANDLE, afterLost.networkHandle)
        assertTrue(logs.any { it.startsWith("lost ") && it.contains("cleared=true") })
    }

    @Test
    fun `stale onLost with old networkHandle does not clear newer session`() {
        val first = NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = repo,
            isWifiTransport = true,
            networkHandle = 7001L,
            rawSsid = "FADHA.NET_40",
            rawBssid = null,
            isCaptive = true,
            isValidated = false
        )!!

        val newer = NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = repo,
            isWifiTransport = true,
            networkHandle = 7002L,
            rawSsid = "#__FADHAA.NET_16",
            rawBssid = null,
            isCaptive = true,
            isValidated = false
        )!!
        assertNotEquals(first.sessionId, newer.sessionId)

        val logs = mutableListOf<String>()
        val afterStaleLost = NetworkSessionShadowBridge.dispatchNetworkLost(
            repository = repo,
            networkHandle = 7001L,
            logger = { logs.add(it) }
        )

        assertTrue(afterStaleLost.isWifiConnected)
        assertEquals(newer.sessionId, afterStaleLost.sessionId)
        assertEquals("#__FADHAA.NET_16", afterStaleLost.ssid)
        assertTrue(logs.any { it.startsWith("stale_lost_ignored ") })
    }

    @Test
    fun `portal notification while disconnected never creates session`() {
        val result = NetworkSessionShadowBridge.onPortalNotification(
            context = app,
            rawNotificationNetworkName = "FADHA.NET_40"
        )

        assertNotNull(result)
        assertFalse(result!!.isWifiConnected)
        assertEquals("", result.ssid)
        assertEquals("", result.sessionId)
    }

    @Test
    fun `portal notification fills missing SSID only while keeping sessionId`() {
        val initial = NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = repo,
            isWifiTransport = true,
            networkHandle = 8001L,
            rawSsid = "<unknown ssid>",
            rawBssid = null,
            isCaptive = true,
            isValidated = false
        )!!
        assertTrue(initial.isSsidMissing)

        val enriched = NetworkSessionShadowBridge.onPortalNotification(
            context = app,
            rawNotificationNetworkName = "FADHA.NET_40"
        )!!

        assertEquals(initial.sessionId, enriched.sessionId)
        assertFalse(enriched.isSsidMissing)
        assertEquals("FADHA.NET_40", enriched.ssid)
        assertEquals("FADHA", enriched.providerKey)
        assertEquals(NetworkDiscoverySource.PORTAL_NOTIFICATION, enriched.discoverySource)
    }

    @Test
    fun `portal notification never overwrites verified SSID`() {
        val verified = NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = repo,
            isWifiTransport = true,
            networkHandle = 8002L,
            rawSsid = "#__FADHAA.NET_16",
            rawBssid = null,
            isCaptive = true,
            isValidated = false
        )!!

        val afterNotification = NetworkSessionShadowBridge.onPortalNotification(
            context = app,
            rawNotificationNetworkName = "OTHER_NET_99"
        )!!

        assertEquals(verified.sessionId, afterNotification.sessionId)
        assertEquals("#__FADHAA.NET_16", afterNotification.ssid)
        assertEquals("FADHA", afterNotification.providerKey)
        assertEquals(NetworkDiscoverySource.NETWORK_CALLBACK, afterNotification.discoverySource)
    }

    @Test
    fun `non wifi transport event never starts wifi session`() {
        val cellularResult = NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = repo,
            isWifiTransport = false,
            networkHandle = 9001L,
            rawSsid = "FADHA.NET_40",
            rawBssid = null,
            isCaptive = false,
            isValidated = true
        )

        assertNull(cellularResult)
        assertFalse(repo.currentSession.value.isWifiConnected)

        val cellularCaps = NetworkSessionShadowBridge.dispatchCapabilitiesChanged(
            repository = repo,
            isWifiTransport = false,
            networkHandle = 9001L,
            rawSsid = "FADHA.NET_40",
            rawBssid = null,
            isCaptive = false,
            isValidated = true
        )
        assertNull(cellularCaps)
        assertFalse(repo.currentSession.value.isWifiConnected)
    }

    @Test
    fun `generic notification phrases never become SSID`() {
        val connectedWithoutSsid = NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = repo,
            isWifiTransport = true,
            networkHandle = 9100L,
            rawSsid = "",
            rawBssid = null,
            isCaptive = true,
            isValidated = false
        )!!
        assertTrue(connectedWithoutSsid.isSsidMissing)

        val genericPhrases = listOf(
            "اضغط هنا",
            "تسجيل الدخول إلى الشبكة",
            "شبكة Wi-Fi",
            "Tap to sign in",
            "Captive Portal"
        )
        for (phrase in genericPhrases) {
            val after = NetworkSessionShadowBridge.onPortalNotification(
                context = app,
                rawNotificationNetworkName = phrase
            )!!
            assertEquals("Generic phrase should not become SSID: $phrase", "", after.ssid)
            assertTrue(after.isSsidMissing)
        }
    }

    @Test
    fun `shadow session updates never modify CardDispatchCoordinator state`() {
        CardDispatchCoordinator.updateDetectedNetwork(app, "LEGACY_NET_1")
        val legacyBefore = CardDispatchCoordinator.detectedNetworkName.value
        val bubbleBefore = CardDispatchCoordinator.isBubbleRunning.value
        val silentBefore = CardDispatchCoordinator.silentLoginState.value

        NetworkSessionShadowBridge.dispatchNetworkAvailable(
            repository = repo,
            isWifiTransport = true,
            networkHandle = 9500L,
            rawSsid = "FADHA.NET_40",
            rawBssid = null,
            isCaptive = true,
            isValidated = false
        )
        NetworkSessionShadowBridge.onPortalNotification(
            context = app,
            rawNotificationNetworkName = "OTHER_PORTAL"
        )
        NetworkSessionShadowBridge.dispatchNetworkLost(
            repository = repo,
            networkHandle = 9500L
        )

        assertEquals(legacyBefore, CardDispatchCoordinator.detectedNetworkName.value)
        assertEquals(bubbleBefore, CardDispatchCoordinator.isBubbleRunning.value)
        assertEquals(silentBefore, CardDispatchCoordinator.silentLoginState.value)
    }
}
