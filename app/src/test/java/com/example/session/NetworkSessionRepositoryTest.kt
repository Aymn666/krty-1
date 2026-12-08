package com.example.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkSessionRepositoryTest {

    private fun createRepo(): Pair<NetworkSessionRepository, () -> Unit> {
        var now = 1_000L
        var nextId = 0
        val repo = NetworkSessionRepository(
            sessionIdGenerator = { "session-${++nextId}" },
            timeProvider = { now },
            ssidCleaner = { raw ->
                val cleaned = raw?.trim()?.removeSurrounding("\"")?.trim().orEmpty()
                if (cleaned.equals("<unknown ssid>", ignoreCase = true)) "" else cleaned
            },
            providerKeyResolver = { ssid ->
                val compact = ssid.orEmpty().uppercase().replace(Regex("[\\s.#_\\-]+"), "")
                when {
                    compact.contains("FADHAA") || compact.contains("FADHA") -> "FADHA"
                    compact.contains("HADATH") -> "AL_HADATH"
                    else -> compact
                }
            }
        )
        val advanceClock = { now += 500L }
        return repo to advanceClock
    }

    @Test
    fun `initial state is disconnected with empty session`() {
        val (repo, _) = createRepo()
        val initial = repo.currentSession.value

        assertFalse(initial.isWifiConnected)
        assertFalse(initial.hasActiveSession)
        assertEquals("", initial.sessionId)
        assertEquals("", initial.ssid)
        assertEquals("", initial.providerKey)
        assertNull(initial.bssid)
        assertEquals(NetworkSession.NO_NETWORK_HANDLE, initial.networkHandle)
    }

    @Test
    fun `onWifiAvailable starts active session and resolves providerKey and gatewayHost`() {
        val (repo, _) = createRepo()

        val session = repo.onWifiAvailable(
            networkHandle = 42L,
            ssid = "\"#__FADHAA.NET_16\"",
            bssid = "AA:BB:CC:DD:EE:FF",
            portalUrl = "http://10.0.0.1/login?dst=http://example.com",
            isCaptive = true,
            isValidated = false
        )

        assertTrue(session.isWifiConnected)
        assertTrue(session.hasActiveSession)
        assertTrue(session.requiresPortalLogin)
        assertEquals("session-1", session.sessionId)
        assertEquals("#__FADHAA.NET_16", session.ssid)
        assertEquals("FADHA", session.providerKey)
        assertEquals("aa:bb:cc:dd:ee:ff", session.bssid)
        assertEquals(42L, session.networkHandle)
        assertEquals("10.0.0.1", session.gatewayHost)
        assertEquals(1_000L, session.startedAt)
    }

    @Test
    fun `bssid roaming on same ssid and handle preserves sessionId and startedAt`() {
        val (repo, advanceClock) = createRepo()

        val first = repo.onWifiAvailable(
            networkHandle = 42L,
            ssid = "FADHA.NET_40",
            bssid = "11:22:33:44:55:66",
            isCaptive = true
        )
        advanceClock()

        val roamed = repo.onWifiCapabilitiesChanged(
            networkHandle = 42L,
            ssid = "FADHA.NET_40",
            bssid = "11:22:33:44:55:77",
            isCaptive = false,
            isValidated = true
        )

        assertEquals(first.sessionId, roamed.sessionId)
        assertEquals(first.startedAt, roamed.startedAt)
        assertEquals(1_500L, roamed.lastUpdatedAt)
        assertEquals("11:22:33:44:55:77", roamed.bssid)
        assertTrue(roamed.isValidated)
        assertFalse(roamed.requiresPortalLogin)
    }

    @Test
    fun `dummy bssid is normalized to null`() {
        val (repo, _) = createRepo()

        val session = repo.onWifiAvailable(
            networkHandle = 10L,
            ssid = "FADHA.NET_40",
            bssid = "02:00:00:00:00:00"
        )

        assertNull(session.bssid)
    }

    @Test
    fun `missing ssid filled later on same handle preserves sessionId`() {
        val (repo, advanceClock) = createRepo()

        val first = repo.onWifiAvailable(
            networkHandle = 77L,
            ssid = "<unknown ssid>",
            isCaptive = true
        )
        assertTrue(first.isSsidMissing)
        assertEquals("session-1", first.sessionId)

        advanceClock()
        val enriched = repo.onWifiCapabilitiesChanged(
            networkHandle = 77L,
            ssid = "FADHA.NET_40",
            isCaptive = true,
            isValidated = false,
            discoverySource = NetworkDiscoverySource.ACTIVE_WIFI_QUERY
        )

        assertEquals(first.sessionId, enriched.sessionId)
        assertFalse(enriched.isSsidMissing)
        assertEquals("FADHA.NET_40", enriched.ssid)
        assertEquals("FADHA", enriched.providerKey)
        assertEquals(NetworkDiscoverySource.ACTIVE_WIFI_QUERY, enriched.discoverySource)
    }

    @Test
    fun `different networkHandle or different ssid rotates sessionId and clears stale portal`() {
        val (repo, advanceClock) = createRepo()

        val first = repo.onWifiAvailable(
            networkHandle = 100L,
            ssid = "FADHA.NET_40",
            portalUrl = "http://192.168.10.1/login",
            isCaptive = true
        )
        advanceClock()

        val switchedBySsid = repo.onWifiAvailable(
            networkHandle = 100L,
            ssid = "AL_HADATH_1",
            isCaptive = true
        )
        assertNotEquals(first.sessionId, switchedBySsid.sessionId)
        assertNull(switchedBySsid.portalUrl)
        assertNull(switchedBySsid.gatewayHost)
        assertEquals("AL_HADATH", switchedBySsid.providerKey)

        advanceClock()
        val switchedByHandle = repo.onWifiAvailable(
            networkHandle = 101L,
            ssid = "AL_HADATH_1",
            isCaptive = true
        )
        assertNotEquals(switchedBySsid.sessionId, switchedByHandle.sessionId)
    }

    @Test
    fun `onWifiLost clears ssid bssid providerKey portalUrl and handle without stale fallback`() {
        val (repo, advanceClock) = createRepo()

        repo.onWifiAvailable(
            networkHandle = 55L,
            ssid = "FADHA.NET_40",
            bssid = "AA:BB:CC:11:22:33",
            portalUrl = "http://10.0.0.1/login",
            isCaptive = true
        )
        advanceClock()

        val lost = repo.onWifiLost(networkHandle = 55L)

        assertFalse(lost.isWifiConnected)
        assertFalse(lost.hasActiveSession)
        assertEquals("", lost.sessionId)
        assertEquals("", lost.ssid)
        assertEquals("", lost.providerKey)
        assertNull(lost.bssid)
        assertNull(lost.portalUrl)
        assertNull(lost.gatewayHost)
        assertEquals(NetworkSession.NO_NETWORK_HANDLE, lost.networkHandle)
        assertEquals(1_500L, lost.lastUpdatedAt)
    }

    @Test
    fun `stale networkHandle in onWifiLost does not clear active session`() {
        val (repo, _) = createRepo()

        val active = repo.onWifiAvailable(
            networkHandle = 200L,
            ssid = "FADHA.NET_40"
        )

        val result = repo.onWifiLost(networkHandle = 199L)

        assertEquals(active, result)
        assertTrue(repo.currentSession.value.isWifiConnected)
        assertEquals("FADHA.NET_40", repo.currentSession.value.ssid)
    }

    @Test
    fun `reconnect after onWifiLost allocates fresh sessionId`() {
        val (repo, advanceClock) = createRepo()

        val first = repo.onWifiAvailable(networkHandle = 55L, ssid = "FADHA.NET_40")
        advanceClock()
        repo.onWifiLost(networkHandle = 55L)
        advanceClock()
        val second = repo.onWifiAvailable(networkHandle = 55L, ssid = "FADHA.NET_40")

        assertNotEquals(first.sessionId, second.sessionId)
        assertEquals(2_000L, second.startedAt)
    }

    @Test
    fun `onPortalNotification never creates session when disconnected and never overwrites verified ssid`() {
        val (repo, advanceClock) = createRepo()

        // Disconnected -> ignored
        val whileDisconnected = repo.onPortalNotification(
            ssid = "FADHA.NET_40",
            portalUrl = "http://10.0.0.1/login"
        )
        assertFalse(whileDisconnected.isWifiConnected)
        assertEquals("", whileDisconnected.ssid)

        // Connected without SSID -> fills SSID and portal URL
        repo.onWifiAvailable(networkHandle = 300L, ssid = "<unknown ssid>", isCaptive = false)
        advanceClock()
        val filled = repo.onPortalNotification(
            ssid = "FADHA.NET_40",
            portalUrl = "http://10.0.0.1/login"
        )
        assertEquals("FADHA.NET_40", filled.ssid)
        assertEquals("FADHA", filled.providerKey)
        assertEquals(NetworkDiscoverySource.PORTAL_NOTIFICATION, filled.discoverySource)
        assertTrue(filled.isCaptive)
        assertEquals("10.0.0.1", filled.gatewayHost)

        // Already has verified SSID -> never overwrites SSID
        advanceClock()
        val afterVerified = repo.onWifiAvailable(
            networkHandle = 301L,
            ssid = "#__FADHAA.NET_16",
            discoverySource = NetworkDiscoverySource.NETWORK_CALLBACK
        )
        val ignoredOverwrite = repo.onPortalNotification(
            ssid = "OTHER_SSID",
            portalUrl = "http://10.0.0.2/login"
        )
        assertEquals(afterVerified.sessionId, ignoredOverwrite.sessionId)
        assertEquals("#__FADHAA.NET_16", ignoredOverwrite.ssid)
        assertEquals(NetworkDiscoverySource.NETWORK_CALLBACK, ignoredOverwrite.discoverySource)
        assertEquals("10.0.0.2", ignoredOverwrite.gatewayHost)
    }

    @Test
    fun `updatePortalUrl ignores mismatched networkHandle and updates matching handle`() {
        val (repo, advanceClock) = createRepo()

        repo.onWifiAvailable(networkHandle = 90L, ssid = "FADHA.NET_40", isCaptive = true)
        advanceClock()

        val ignored = repo.updatePortalUrl(
            portalUrl = "http://10.9.9.9/login",
            networkHandle = 91L
        )
        assertNull(ignored.portalUrl)

        val updated = repo.updatePortalUrl(
            portalUrl = "http://10.8.8.8/login",
            networkHandle = 90L
        )
        assertEquals("http://10.8.8.8/login", updated.portalUrl)
        assertEquals("10.8.8.8", updated.gatewayHost)
    }

    @Test
    fun `default repository resolves provider key via pure normalizer without legacy store`() {
        val repo = NetworkSessionRepository()
        val session = repo.onWifiAvailable(
            networkHandle = 123L,
            ssid = "\"#__FADHAA.NET_16\"",
            isCaptive = true
        )

        assertEquals("#__FADHAA.NET_16", session.ssid)
        assertEquals("FADHA", session.providerKey)
        assertTrue(session.hasActiveSession)
    }
}
