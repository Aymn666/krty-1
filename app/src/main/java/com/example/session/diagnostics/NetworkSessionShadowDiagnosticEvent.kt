package com.example.session.diagnostics

import com.example.session.NetworkDiscoverySource

/**
 * Event categories captured exclusively in Shadow Mode for on-device inspection.
 */
enum class ShadowDiagnosticEventType {
    AVAILABLE,
    CAPABILITIES_CHANGED,
    PORTAL_NOTIFICATION,
    SESSION_ROTATED,
    SESSION_PRESERVED,
    NETWORK_LOST,
    STALE_LOST_IGNORED,
    SHADOW_SKIPPED
}

/**
 * Redacted, privacy-safe snapshot of a Shadow Mode network session event.
 * Never carries card codes, cookies, full URLs, query parameters, passwords, or full MAC/BSSID.
 */
data class NetworkSessionShadowDiagnosticEvent(
    val timestamp: Long,
    val eventType: ShadowDiagnosticEventType,
    val shortSessionId: String,
    val networkHandle: Long,
    val ssid: String,
    val providerKey: String,
    val isWifiConnected: Boolean,
    val isSsidMissing: Boolean,
    val isCaptive: Boolean,
    val isValidated: Boolean,
    val discoverySource: NetworkDiscoverySource,
    val sessionChanged: Boolean,
    val trustedSsidReplaced: Boolean = false,
    val maskedBssid: String = "-",
    val ignoreReason: String? = null
)
