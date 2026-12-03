package com.example.bridge

import java.util.Locale

enum class BridgeTab {
    OWNER,
    FRIEND
}

data class ConnectedPeerStats(
    val ipAddress: String,
    val deviceName: String,
    val connectedAtMs: Long,
    val lastActiveAtMs: Long,
    val downloadedBytes: Long = 0L,
    val uploadedBytes: Long = 0L,
    val currentDownloadSpeedBps: Long = 0L,
    val quotaLimitBytes: Long = 0L, // 0L = Unlimited
    val speedLimitBps: Long = 0L,   // 0L = Unlimited
    val isBlocked: Boolean = false
) {
    val totalConsumedBytes: Long
        get() = downloadedBytes + uploadedBytes

    val isQuotaExceeded: Boolean
        get() = quotaLimitBytes > 0L && totalConsumedBytes >= quotaLimitBytes

    val quotaProgress: Float
        get() = if (quotaLimitBytes <= 0L) 0f else (totalConsumedBytes.toFloat() / quotaLimitBytes).coerceIn(0f, 1f)
}

data class BridgeOwnerUiState(
    val isRunning: Boolean = false,
    val isHotspotActive: Boolean = false,
    val ownerDisplayName: String = "صديقك",
    val hostIp: String = DEFAULT_HOTSPOT_IP,
    val proxyPort: Int = DEFAULT_PROXY_PORT,
    val socksPort: Int = DEFAULT_SOCKS_PORT,
    val portalPort: Int = DEFAULT_PORTAL_PORT,
    val dnsPort: Int = DEFAULT_DNS_PORT,
    val passwordEnabled: Boolean = false,
    val password: String = "",
    val defaultQuotaBytes: Long = 0L,
    val defaultSpeedLimitBps: Long = 0L,
    val totalBytesShared: Long = 0L,
    val peers: List<ConnectedPeerStats> = emptyList(),
    val statusMessage: String = ""
) {
    val activePeerCount: Int
        get() = peers.count { !it.isBlocked && !it.isQuotaExceeded }

    val magicPortalUrl: String
        get() = "http://$hostIp:$portalPort"

    val wpadPacUrl: String
        get() = "http://$hostIp:$portalPort/wpad.dat"

    val proxyAddressText: String
        get() = "$hostIp:$proxyPort"

    val socksAddressText: String
        get() = "$hostIp:$socksPort"
}

data class DiscoveredBridge(
    val hostIp: String,
    val proxyPort: Int = DEFAULT_PROXY_PORT,
    val socksPort: Int = DEFAULT_SOCKS_PORT,
    val portalPort: Int = DEFAULT_PORTAL_PORT,
    val dnsPort: Int = DEFAULT_DNS_PORT,
    val ownerName: String = "مُشارك قريب",
    val passwordRequired: Boolean = false,
    val discoveredAtMs: Long = System.currentTimeMillis()
)

data class BridgeFriendUiState(
    val isScanning: Boolean = false,
    val discoveredBridge: DiscoveredBridge? = null,
    val manualHost: String = DEFAULT_HOTSPOT_IP,
    val manualProxyPort: Int = DEFAULT_PROXY_PORT,
    val manualSocksPort: Int = DEFAULT_SOCKS_PORT,
    val enteredPassword: String = "",
    val isVpnConnecting: Boolean = false,
    val isVpnConnected: Boolean = false,
    val vpnBytesTransferred: Long = 0L,
    val errorMessage: String = "",
    val statusMessage: String = ""
)

const val DEFAULT_HOTSPOT_IP = "192.168.43.1"
const val DEFAULT_PROXY_PORT = 8080
const val DEFAULT_SOCKS_PORT = 8081
const val DEFAULT_PORTAL_PORT = 8088
const val DEFAULT_DNS_PORT = 8053
const val DISCOVERY_UDP_PORT = 47888

object BridgeFormatters {

    fun formatBytes(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe < 1024L -> "$safe B"
            safe < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", safe / 1024.0)
            safe < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", safe / (1024.0 * 1024.0))
            else -> String.format(Locale.US, "%.2f GB", safe / (1024.0 * 1024.0 * 1024.0))
        }
    }

    fun formatSpeed(bytesPerSec: Long): String {
        val safe = bytesPerSec.coerceAtLeast(0L)
        return when {
            safe < 1024L -> "$safe B/s"
            safe < 1024L * 1024L -> String.format(Locale.US, "%.0f KB/s", safe / 1024.0)
            else -> String.format(Locale.US, "%.2f MB/s", safe / (1024.0 * 1024.0))
        }
    }

    fun quotaLabel(bytes: Long): String {
        return when (bytes) {
            0L -> "بدون حد"
            200L * 1024L * 1024L -> "200 ميجا"
            500L * 1024L * 1024L -> "500 ميجا"
            1024L * 1024L * 1024L -> "1 جيجا"
            2L * 1024L * 1024L * 1024L -> "2 جيجا"
            else -> formatBytes(bytes)
        }
    }

    fun speedLimitLabel(bps: Long): String {
        return when (bps) {
            0L -> "سرعة مفتوحة"
            512L * 1024L -> "512 KB/s"
            1024L * 1024L -> "1 ميجا/ث"
            2L * 1024L * 1024L -> "2 ميجا/ث"
            5L * 1024L * 1024L -> "5 ميجا/ث"
            else -> formatSpeed(bps)
        }
    }
}
