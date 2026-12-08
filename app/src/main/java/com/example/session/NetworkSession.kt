package com.example.session

/**
 * Source that produced or enriched the current [NetworkSession] snapshot.
 */
enum class NetworkDiscoverySource {
    NETWORK_CALLBACK,
    ACTIVE_WIFI_QUERY,
    PORTAL_NOTIFICATION,
    NONE
}

/**
 * Immutable snapshot of the active Wi-Fi / Captive Portal network session.
 * Pure Kotlin model with no Android framework dependencies.
 */
data class NetworkSession(
    val sessionId: String = "",
    val ssid: String = "",
    val bssid: String? = null,
    val providerKey: String = "",
    val networkHandle: Long = NO_NETWORK_HANDLE,
    val portalUrl: String? = null,
    val gatewayHost: String? = null,
    val isWifiConnected: Boolean = false,
    val isCaptive: Boolean = false,
    val isValidated: Boolean = false,
    val discoverySource: NetworkDiscoverySource = NetworkDiscoverySource.NONE,
    val startedAt: Long = 0L,
    val lastUpdatedAt: Long = 0L
) {
    val isSsidMissing: Boolean
        get() = isWifiConnected && ssid.isBlank()

    val hasUsableNetworkHandle: Boolean
        get() = networkHandle >= 0L

    val hasActiveSession: Boolean
        get() = isWifiConnected && sessionId.isNotBlank()

    val requiresPortalLogin: Boolean
        get() = isWifiConnected && isCaptive && !isValidated

    companion object {
        const val NO_NETWORK_HANDLE: Long = -1L

        val Disconnected = NetworkSession()
    }
}
