package com.example.session

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.URI
import java.util.Locale
import java.util.UUID

/**
 * Standalone single source of truth for the active Wi-Fi network session.
 *
 * Key session invariants:
 * - A BSSID change alone (AP roaming on the same Wi-Fi connection) updates `bssid`
 *   in place and NEVER rotates `sessionId`.
 * - A new `sessionId` is allocated only when transitioning from disconnected to connected,
 *   changing to a different usable `networkHandle`, reconnecting after `onWifiLost`, or
 *   switching between two distinct non-blank SSIDs.
 * - `onWifiLost` clears `ssid`, `bssid`, `providerKey`, `portalUrl`, `gatewayHost`, and
 *   `networkHandle` without retaining stale network names as fallback.
 */
class NetworkSessionRepository(
    private val sessionIdGenerator: () -> String = { UUID.randomUUID().toString() },
    private val timeProvider: () -> Long = { System.currentTimeMillis() },
    private val ssidCleaner: (String?) -> String = NetworkIdentityNormalizer::cleanSsid,
    private val providerKeyResolver: (String?) -> String = NetworkIdentityNormalizer::providerKey
) {

    private val lock = Any()
    private val _currentSession = MutableStateFlow(NetworkSession.Disconnected)
    val currentSession: StateFlow<NetworkSession> = _currentSession.asStateFlow()

    fun onWifiAvailable(
        networkHandle: Long = NetworkSession.NO_NETWORK_HANDLE,
        ssid: String? = null,
        bssid: String? = null,
        portalUrl: String? = null,
        gatewayHost: String? = null,
        isCaptive: Boolean = false,
        isValidated: Boolean = false,
        discoverySource: NetworkDiscoverySource = NetworkDiscoverySource.NETWORK_CALLBACK
    ): NetworkSession {
        return updateConnectedSession(
            networkHandle = networkHandle,
            rawSsid = ssid,
            rawBssid = bssid,
            portalUrl = portalUrl,
            gatewayHost = gatewayHost,
            isCaptive = isCaptive,
            isValidated = isValidated,
            discoverySource = discoverySource
        )
    }

    fun onWifiCapabilitiesChanged(
        networkHandle: Long = NetworkSession.NO_NETWORK_HANDLE,
        ssid: String? = null,
        bssid: String? = null,
        isCaptive: Boolean,
        isValidated: Boolean,
        portalUrl: String? = null,
        gatewayHost: String? = null,
        discoverySource: NetworkDiscoverySource = NetworkDiscoverySource.NETWORK_CALLBACK
    ): NetworkSession {
        return updateConnectedSession(
            networkHandle = networkHandle,
            rawSsid = ssid,
            rawBssid = bssid,
            portalUrl = portalUrl,
            gatewayHost = gatewayHost,
            isCaptive = isCaptive,
            isValidated = isValidated,
            discoverySource = discoverySource
        )
    }

    fun onWifiLost(networkHandle: Long = NetworkSession.NO_NETWORK_HANDLE): NetworkSession {
        synchronized(lock) {
            val current = _currentSession.value
            if (!current.isWifiConnected && current == NetworkSession.Disconnected) {
                return current
            }
            if (networkHandle >= 0L &&
                current.hasUsableNetworkHandle &&
                current.networkHandle != networkHandle
            ) {
                return current
            }
            val cleared = NetworkSession.Disconnected.copy(
                lastUpdatedAt = timeProvider()
            )
            _currentSession.value = cleared
            return cleared
        }
    }

    /**
     * Incorporates an OS captive-portal notification as an auxiliary hint only.
     * - Never fabricates a connected session when Wi-Fi is disconnected.
     * - Never overwrites an already verified non-blank SSID from NetworkCallback/Wi-Fi query.
     */
    fun onPortalNotification(
        ssid: String?,
        portalUrl: String? = null,
        gatewayHost: String? = null
    ): NetworkSession {
        synchronized(lock) {
            val current = _currentSession.value
            if (!current.isWifiConnected) {
                return current
            }

            val cleanHintSsid = ssidCleaner(ssid)
            val resolvedSsid = if (current.ssid.isBlank() && cleanHintSsid.isNotBlank()) {
                cleanHintSsid
            } else {
                current.ssid
            }
            val resolvedProviderKey = if (resolvedSsid.isNotBlank()) {
                providerKeyResolver(resolvedSsid)
            } else {
                current.providerKey
            }

            val cleanUrl = portalUrl?.trim()?.takeIf { it.isNotBlank() } ?: current.portalUrl
            val cleanHost = resolveGatewayHost(gatewayHost, cleanUrl) ?: current.gatewayHost
            val resolvedSource = if (current.ssid.isBlank() && cleanHintSsid.isNotBlank()) {
                NetworkDiscoverySource.PORTAL_NOTIFICATION
            } else {
                current.discoverySource
            }

            val next = current.copy(
                ssid = resolvedSsid,
                providerKey = resolvedProviderKey,
                portalUrl = cleanUrl,
                gatewayHost = cleanHost,
                isCaptive = if (!current.isValidated) true else current.isCaptive,
                discoverySource = resolvedSource,
                lastUpdatedAt = timeProvider()
            )
            _currentSession.value = next
            return next
        }
    }

    fun updatePortalUrl(
        portalUrl: String?,
        gatewayHost: String? = null,
        networkHandle: Long = NetworkSession.NO_NETWORK_HANDLE
    ): NetworkSession {
        synchronized(lock) {
            val current = _currentSession.value
            if (!current.isWifiConnected) {
                return current
            }
            if (networkHandle >= 0L &&
                current.hasUsableNetworkHandle &&
                current.networkHandle != networkHandle
            ) {
                return current
            }

            val cleanUrl = portalUrl?.trim()?.takeIf { it.isNotBlank() } ?: current.portalUrl
            val cleanHost = resolveGatewayHost(gatewayHost, cleanUrl) ?: current.gatewayHost
            if (cleanUrl == current.portalUrl && cleanHost == current.gatewayHost) {
                return current
            }

            val next = current.copy(
                portalUrl = cleanUrl,
                gatewayHost = cleanHost,
                lastUpdatedAt = timeProvider()
            )
            _currentSession.value = next
            return next
        }
    }

    fun reset(): NetworkSession {
        synchronized(lock) {
            _currentSession.value = NetworkSession.Disconnected
            return NetworkSession.Disconnected
        }
    }

    private fun updateConnectedSession(
        networkHandle: Long,
        rawSsid: String?,
        rawBssid: String?,
        portalUrl: String?,
        gatewayHost: String?,
        isCaptive: Boolean,
        isValidated: Boolean,
        discoverySource: NetworkDiscoverySource
    ): NetworkSession {
        synchronized(lock) {
            val now = timeProvider()
            val current = _currentSession.value
            val cleanIncomingSsid = ssidCleaner(rawSsid)
            val cleanIncomingBssid = normalizeBssid(rawBssid)
            val normalizedHandle = if (networkHandle >= 0L) networkHandle else NetworkSession.NO_NETWORK_HANDLE

            val wasDisconnected = !current.isWifiConnected || current.sessionId.isBlank()
            val handleChanged = normalizedHandle >= 0L &&
                current.hasUsableNetworkHandle &&
                normalizedHandle != current.networkHandle
            val ssidChanged = cleanIncomingSsid.isNotBlank() &&
                current.ssid.isNotBlank() &&
                !current.ssid.equals(cleanIncomingSsid, ignoreCase = true)

            val shouldStartNewSession = wasDisconnected || handleChanged || ssidChanged

            val nextSessionId = if (shouldStartNewSession) {
                sessionIdGenerator()
            } else {
                current.sessionId
            }
            val nextStartedAt = if (shouldStartNewSession) {
                now
            } else {
                current.startedAt
            }

            val nextSsid = if (shouldStartNewSession) {
                cleanIncomingSsid
            } else {
                cleanIncomingSsid.ifBlank { current.ssid }
            }
            val nextProviderKey = if (nextSsid.isNotBlank()) {
                providerKeyResolver(nextSsid)
            } else {
                ""
            }
            val nextBssid = if (shouldStartNewSession) {
                cleanIncomingBssid
            } else {
                cleanIncomingBssid ?: current.bssid
            }
            val nextHandle = if (shouldStartNewSession) {
                normalizedHandle
            } else if (normalizedHandle >= 0L) {
                normalizedHandle
            } else {
                current.networkHandle
            }

            val cleanUrl = portalUrl?.trim()?.takeIf { it.isNotBlank() }
                ?: if (shouldStartNewSession) null else current.portalUrl
            val cleanHost = resolveGatewayHost(gatewayHost, cleanUrl)
                ?: if (shouldStartNewSession) null else current.gatewayHost

            val nextSource = when {
                discoverySource != NetworkDiscoverySource.NONE -> discoverySource
                shouldStartNewSession -> NetworkDiscoverySource.NONE
                else -> current.discoverySource
            }

            val next = NetworkSession(
                sessionId = nextSessionId,
                ssid = nextSsid,
                bssid = nextBssid,
                providerKey = nextProviderKey,
                networkHandle = nextHandle,
                portalUrl = cleanUrl,
                gatewayHost = cleanHost,
                isWifiConnected = true,
                isCaptive = isCaptive,
                isValidated = isValidated,
                discoverySource = nextSource,
                startedAt = nextStartedAt,
                lastUpdatedAt = now
            )
            _currentSession.value = next
            return next
        }
    }

    private fun normalizeBssid(raw: String?): String? {
        val cleaned = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (cleaned.isEmpty() || cleaned == DUMMY_BSSID) return null
        return cleaned
    }

    private fun resolveGatewayHost(rawHost: String?, portalUrl: String?): String? {
        val explicit = rawHost?.trim()?.takeIf { it.isNotBlank() }
        if (explicit != null) return explicit
        if (portalUrl.isNullOrBlank()) return null
        return runCatching {
            URI(portalUrl).host?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    companion object {
        private const val DUMMY_BSSID = "02:00:00:00:00:00"
    }
}
