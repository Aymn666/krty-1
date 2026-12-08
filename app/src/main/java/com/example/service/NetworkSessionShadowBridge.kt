package com.example.service

import android.content.Context
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.os.Build
import android.util.Log
import com.example.BuildConfig
import com.example.KartiApplication
import com.example.session.NetworkDiscoverySource
import com.example.session.NetworkIdentityNormalizer
import com.example.session.NetworkSession
import com.example.session.NetworkSessionRepository
import com.example.session.diagnostics.NetworkSessionShadowDiagnosticEvent
import com.example.session.diagnostics.NetworkSessionShadowDiagnosticStore
import com.example.session.diagnostics.ShadowDiagnosticEventType
import java.util.Locale

/**
 * Shadow Mode bridge that feeds live Wi-Fi network callbacks and portal notifications into the
 * single [KartiApplication.networkSessionRepository] and [KartiApplication.shadowDiagnosticStore]
 * without affecting legacy production state.
 */
internal object NetworkSessionShadowBridge {

    const val SHADOW_TAG = "NETWORK_SESSION_SHADOW"

    private val GENERIC_NOTIFICATION_PHRASES = setOf(
        "اضغط هنا",
        "اضغط لتسجيل الدخول",
        "انقر هنا",
        "انقر لتسجيل الدخول",
        "تسجيل الدخول إلى الشبكة",
        "تسجيل الدخول الى الشبكة",
        "سجل الدخول إلى الشبكة",
        "سجّل الدخول إلى الشبكة",
        "دخول إلى الشبكة",
        "الشبكة",
        "شبكة wi-fi",
        "شبكة wifi",
        "شبكة",
        "wi-fi network",
        "wifi network",
        "captive portal",
        "sign in to wi-fi network",
        "sign in to wifi network",
        "sign in to network",
        "tap to sign in",
        "wi-fi",
        "wifi"
    )

    fun resolveRepositoryOrNull(
        context: Context?,
        logger: (String) -> Unit = ::debugLog
    ): NetworkSessionRepository? {
        val app = KartiApplication.fromOrNull(context)
        if (app == null) {
            val typeName = context?.applicationContext?.javaClass?.simpleName ?: "null"
            logger("shadow_skipped reason=unexpected_context contextType=$typeName")
            return null
        }
        return app.networkSessionRepository
    }

    fun resolveDiagnosticStoreOrNull(context: Context?): NetworkSessionShadowDiagnosticStore? =
        KartiApplication.fromOrNull(context)?.shadowDiagnosticStore

    fun onNetworkAvailable(
        context: Context,
        network: Network,
        caps: NetworkCapabilities?,
        linkProperties: LinkProperties? = null,
        logger: (String) -> Unit = ::debugLog
    ): NetworkSession? {
        val repo = resolveRepositoryOrNull(context, logger) ?: return null
        val store = resolveDiagnosticStoreOrNull(context)
        val isWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val wifiInfo = extractWifiInfo(caps)
        val isCaptive = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) == true
        val isValidated = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true

        return dispatchNetworkAvailable(
            repository = repo,
            isWifiTransport = isWifi,
            networkHandle = network.networkHandle,
            rawSsid = wifiInfo?.ssid,
            rawBssid = wifiInfo?.bssid,
            isCaptive = isCaptive,
            isValidated = isValidated,
            portalUrl = extractPortalUrl(linkProperties),
            gatewayHost = extractGatewayHost(linkProperties),
            diagnosticStore = store,
            logger = logger
        )
    }

    fun onNetworkCapabilitiesChanged(
        context: Context,
        network: Network,
        caps: NetworkCapabilities,
        linkProperties: LinkProperties? = null,
        logger: (String) -> Unit = ::debugLog
    ): NetworkSession? {
        val repo = resolveRepositoryOrNull(context, logger) ?: return null
        val store = resolveDiagnosticStoreOrNull(context)
        val isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        val wifiInfo = extractWifiInfo(caps)
        val isCaptive = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
        val isValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)

        return dispatchCapabilitiesChanged(
            repository = repo,
            isWifiTransport = isWifi,
            networkHandle = network.networkHandle,
            rawSsid = wifiInfo?.ssid,
            rawBssid = wifiInfo?.bssid,
            isCaptive = isCaptive,
            isValidated = isValidated,
            portalUrl = extractPortalUrl(linkProperties),
            gatewayHost = extractGatewayHost(linkProperties),
            diagnosticStore = store,
            logger = logger
        )
    }

    fun onNetworkLost(
        context: Context,
        network: Network,
        logger: (String) -> Unit = ::debugLog
    ): NetworkSession? {
        val repo = resolveRepositoryOrNull(context, logger) ?: return null
        val store = resolveDiagnosticStoreOrNull(context)
        return dispatchNetworkLost(
            repository = repo,
            networkHandle = network.networkHandle,
            diagnosticStore = store,
            logger = logger
        )
    }

    fun onPortalNotification(
        context: Context,
        rawNotificationNetworkName: String?,
        portalUrl: String? = null,
        gatewayHost: String? = null,
        logger: (String) -> Unit = ::debugLog
    ): NetworkSession? {
        val repo = resolveRepositoryOrNull(context, logger) ?: return null
        val store = resolveDiagnosticStoreOrNull(context)
        return dispatchPortalNotification(
            repository = repo,
            rawNotificationNetworkName = rawNotificationNetworkName,
            portalUrl = portalUrl,
            gatewayHost = gatewayHost,
            diagnosticStore = store,
            logger = logger
        )
    }

    internal fun dispatchNetworkAvailable(
        repository: NetworkSessionRepository,
        isWifiTransport: Boolean,
        networkHandle: Long,
        rawSsid: String?,
        rawBssid: String?,
        isCaptive: Boolean,
        isValidated: Boolean,
        portalUrl: String? = null,
        gatewayHost: String? = null,
        diagnosticStore: NetworkSessionShadowDiagnosticStore? = null,
        logger: (String) -> Unit = ::debugLog
    ): NetworkSession? {
        if (!isWifiTransport) {
            recordDiagnosticSafely(
                store = diagnosticStore,
                eventType = ShadowDiagnosticEventType.SHADOW_SKIPPED,
                session = repository.currentSession.value,
                networkHandle = networkHandle,
                sessionChanged = false,
                ignoreReason = "non_wifi_transport"
            )
            return null
        }

        val before = repository.currentSession.value
        val cleanSsid = NetworkIdentityNormalizer.cleanSsid(rawSsid)
        val after = repository.onWifiAvailable(
            networkHandle = networkHandle,
            ssid = cleanSsid,
            bssid = rawBssid,
            portalUrl = portalUrl,
            gatewayHost = gatewayHost,
            isCaptive = isCaptive,
            isValidated = isValidated,
            discoverySource = NetworkDiscoverySource.NETWORK_CALLBACK
        )
        logSessionUpdate("available", before, after, logger)
        recordSessionEventSequence(
            store = diagnosticStore,
            primaryType = ShadowDiagnosticEventType.AVAILABLE,
            before = before,
            after = after
        )
        return after
    }

    internal fun dispatchCapabilitiesChanged(
        repository: NetworkSessionRepository,
        isWifiTransport: Boolean,
        networkHandle: Long,
        rawSsid: String?,
        rawBssid: String?,
        isCaptive: Boolean,
        isValidated: Boolean,
        portalUrl: String? = null,
        gatewayHost: String? = null,
        diagnosticStore: NetworkSessionShadowDiagnosticStore? = null,
        logger: (String) -> Unit = ::debugLog
    ): NetworkSession? {
        if (!isWifiTransport) {
            recordDiagnosticSafely(
                store = diagnosticStore,
                eventType = ShadowDiagnosticEventType.SHADOW_SKIPPED,
                session = repository.currentSession.value,
                networkHandle = networkHandle,
                sessionChanged = false,
                ignoreReason = "non_wifi_transport"
            )
            return null
        }

        val before = repository.currentSession.value
        val cleanSsid = NetworkIdentityNormalizer.cleanSsid(rawSsid)
        val after = repository.onWifiCapabilitiesChanged(
            networkHandle = networkHandle,
            ssid = cleanSsid,
            bssid = rawBssid,
            isCaptive = isCaptive,
            isValidated = isValidated,
            portalUrl = portalUrl,
            gatewayHost = gatewayHost,
            discoverySource = NetworkDiscoverySource.NETWORK_CALLBACK
        )
        logSessionUpdate("capabilities", before, after, logger)

        val lastRecorded = diagnosticStore?.events?.value?.lastOrNull()
        val isRedundantCapabilitiesTick = before.hasActiveSession &&
            after.sessionId == before.sessionId &&
            after.ssid == before.ssid &&
            after.bssid == before.bssid &&
            after.networkHandle == before.networkHandle &&
            after.isCaptive == before.isCaptive &&
            after.isValidated == before.isValidated &&
            lastRecorded?.eventType == ShadowDiagnosticEventType.SESSION_PRESERVED &&
            lastRecorded.networkHandle == after.networkHandle &&
            lastRecorded.isCaptive == after.isCaptive &&
            lastRecorded.isValidated == after.isValidated &&
            lastRecorded.ssid == after.ssid &&
            lastRecorded.maskedBssid == maskBssid(after.bssid)

        if (!isRedundantCapabilitiesTick) {
            recordSessionEventSequence(
                store = diagnosticStore,
                primaryType = ShadowDiagnosticEventType.CAPABILITIES_CHANGED,
                before = before,
                after = after
            )
        }
        return after
    }

    internal fun dispatchNetworkLost(
        repository: NetworkSessionRepository,
        networkHandle: Long,
        diagnosticStore: NetworkSessionShadowDiagnosticStore? = null,
        logger: (String) -> Unit = ::debugLog
    ): NetworkSession {
        val before = repository.currentSession.value
        val after = repository.onWifiLost(networkHandle)
        if (before.isWifiConnected && !after.isWifiConnected) {
            logger("lost handle=$networkHandle cleared=true prevSession=${shortSessionId(before.sessionId)}")
            recordDiagnosticSafely(
                store = diagnosticStore,
                eventType = ShadowDiagnosticEventType.NETWORK_LOST,
                session = after,
                networkHandle = networkHandle,
                sessionChanged = true,
                overrideShortSessionId = NetworkSessionShadowDiagnosticStore.shortenSessionId(before.sessionId)
            )
        } else if (before.isWifiConnected && after.isWifiConnected) {
            logger(
                "stale_lost_ignored handle=$networkHandle activeHandle=${after.networkHandle} session=${shortSessionId(after.sessionId)}"
            )
            recordDiagnosticSafely(
                store = diagnosticStore,
                eventType = ShadowDiagnosticEventType.STALE_LOST_IGNORED,
                session = after,
                networkHandle = networkHandle,
                sessionChanged = false,
                ignoreReason = "stale_network_handle"
            )
        }
        return after
    }

    internal fun dispatchPortalNotification(
        repository: NetworkSessionRepository,
        rawNotificationNetworkName: String?,
        portalUrl: String? = null,
        gatewayHost: String? = null,
        diagnosticStore: NetworkSessionShadowDiagnosticStore? = null,
        logger: (String) -> Unit = ::debugLog
    ): NetworkSession {
        val before = repository.currentSession.value
        val safeSsid = sanitizeNotificationSsid(rawNotificationNetworkName)
        val after = repository.onPortalNotification(
            ssid = safeSsid,
            portalUrl = portalUrl,
            gatewayHost = gatewayHost
        )
        logger(
            "portal_notification connected=${after.isWifiConnected} " +
                "ssidMissingBefore=${before.isSsidMissing} " +
                "ssidMissingAfter=${after.isSsidMissing} " +
                "provider=${after.providerKey.ifBlank { "-" }} " +
                "src=${after.discoverySource.name} " +
                "session=${shortSessionId(after.sessionId)}"
        )

        val reason = when {
            !after.isWifiConnected -> "wifi_disconnected"
            !rawNotificationNetworkName.isNullOrBlank() && safeSsid.isBlank() -> "generic_notification_text"
            before.ssid.isNotBlank() && safeSsid.isNotBlank() && !before.ssid.equals(safeSsid, ignoreCase = true) ->
                "verified_ssid_preserved"
            else -> null
        }
        recordDiagnosticSafely(
            store = diagnosticStore,
            eventType = ShadowDiagnosticEventType.PORTAL_NOTIFICATION,
            session = after,
            networkHandle = after.networkHandle,
            sessionChanged = after.sessionId != before.sessionId,
            trustedSsidReplaced = false,
            ignoreReason = reason
        )
        return after
    }

    internal fun sanitizeNotificationSsid(rawSsid: String?): String {
        val cleaned = NetworkIdentityNormalizer.cleanSsid(rawSsid)
        if (cleaned.isBlank()) return ""
        val lower = cleaned.lowercase(Locale.ROOT)
        if (lower in GENERIC_NOTIFICATION_PHRASES ||
            GENERIC_NOTIFICATION_PHRASES.any { lower == it || lower.startsWith("اضغط ") || lower.startsWith("انقر ") }
        ) {
            return ""
        }
        return cleaned
    }

    internal fun maskBssid(bssid: String?): String {
        val clean = bssid?.trim().orEmpty()
        if (clean.isBlank()) return "-"
        val parts = clean.split(':')
        return if (parts.size == 6) {
            "${parts[0]}:${parts[1]}:••:••:${parts[4]}:${parts[5]}".lowercase(Locale.ROOT)
        } else {
            "••••"
        }
    }

    private fun recordSessionEventSequence(
        store: NetworkSessionShadowDiagnosticStore?,
        primaryType: ShadowDiagnosticEventType,
        before: NetworkSession,
        after: NetworkSession
    ) {
        if (store == null) return
        val rotated = after.sessionId.isNotBlank() && after.sessionId != before.sessionId
        val preserved = before.hasActiveSession && after.sessionId == before.sessionId

        recordDiagnosticSafely(
            store = store,
            eventType = primaryType,
            session = after,
            networkHandle = after.networkHandle,
            sessionChanged = rotated
        )
        if (rotated) {
            recordDiagnosticSafely(
                store = store,
                eventType = ShadowDiagnosticEventType.SESSION_ROTATED,
                session = after,
                networkHandle = after.networkHandle,
                sessionChanged = true
            )
        } else if (preserved) {
            recordDiagnosticSafely(
                store = store,
                eventType = ShadowDiagnosticEventType.SESSION_PRESERVED,
                session = after,
                networkHandle = after.networkHandle,
                sessionChanged = false
            )
        }
    }

    private fun recordDiagnosticSafely(
        store: NetworkSessionShadowDiagnosticStore?,
        eventType: ShadowDiagnosticEventType,
        session: NetworkSession,
        networkHandle: Long,
        sessionChanged: Boolean,
        trustedSsidReplaced: Boolean = false,
        ignoreReason: String? = null,
        overrideShortSessionId: String? = null
    ) {
        if (store == null) return
        runCatching {
            val timestamp = session.lastUpdatedAt.takeIf { it > 0L } ?: System.currentTimeMillis()
            store.recordEvent(
                NetworkSessionShadowDiagnosticEvent(
                    timestamp = timestamp,
                    eventType = eventType,
                    shortSessionId = overrideShortSessionId
                        ?: NetworkSessionShadowDiagnosticStore.shortenSessionId(session.sessionId),
                    networkHandle = networkHandle,
                    ssid = session.ssid,
                    providerKey = session.providerKey,
                    isWifiConnected = session.isWifiConnected,
                    isSsidMissing = session.isSsidMissing,
                    isCaptive = session.isCaptive,
                    isValidated = session.isValidated,
                    discoverySource = session.discoverySource,
                    sessionChanged = sessionChanged,
                    trustedSsidReplaced = trustedSsidReplaced,
                    maskedBssid = maskBssid(session.bssid),
                    ignoreReason = ignoreReason
                )
            )
        }
    }

    private fun logSessionUpdate(
        event: String,
        before: NetworkSession,
        after: NetworkSession,
        logger: (String) -> Unit
    ) {
        val rotated = after.sessionId.isNotBlank() && after.sessionId != before.sessionId
        val preserved = before.hasActiveSession && after.sessionId == before.sessionId
        val transitionTag = when {
            rotated -> "session_rotated"
            preserved -> "session_preserved"
            else -> "session_state"
        }
        logger(
            "$event $transitionTag session=${shortSessionId(after.sessionId)} " +
                "rotated=$rotated handle=${after.networkHandle} " +
                "provider=${after.providerKey.ifBlank { "-" }} " +
                "ssidMissing=${after.isSsidMissing} " +
                "captive=${after.isCaptive} validated=${after.isValidated} " +
                "src=${after.discoverySource.name} bssid=${maskBssid(after.bssid)}"
        )
    }

    private fun shortSessionId(sessionId: String): String =
        NetworkSessionShadowDiagnosticStore.shortenSessionId(sessionId)

    private fun extractWifiInfo(caps: NetworkCapabilities?): WifiInfo? {
        if (caps == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return caps.transportInfo as? WifiInfo
    }

    private fun extractPortalUrl(linkProperties: LinkProperties?): String? = null

    private fun extractGatewayHost(linkProperties: LinkProperties?): String? {
        if (linkProperties == null) return null
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val dhcpHost = linkProperties.dhcpServerAddress?.hostAddress
                if (!dhcpHost.isNullOrBlank() && !dhcpHost.contains(':')) {
                    return@runCatching dhcpHost
                }
            }
            linkProperties.routes
                .firstOrNull { it.isDefaultRoute && it.gateway != null && !it.gateway!!.isLoopbackAddress }
                ?.gateway
                ?.hostAddress
                ?.takeIf { it.isNotBlank() && !it.contains(':') }
        }.getOrNull()
    }

    private fun debugLog(message: String) {
        if (BuildConfig.DEBUG) {
            runCatching { Log.d(SHADOW_TAG, message) }
        }
    }
}
