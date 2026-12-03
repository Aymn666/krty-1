package com.example.bridge

import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * Thread-safe registry maintaining live per-peer traffic counters, rolling download speeds,
 * data quotas, bandwidth caps, blocklist, optional password authentication, and socket handles
 * so any peer can be disconnected instantaneously without root.
 */
object BridgeTrafficRegistry {

    private data class MutablePeerState(
        val ipAddress: String,
        var deviceName: String,
        val connectedAtMs: Long,
        var lastActiveAtMs: Long,
        val downloadedBytes: AtomicLong = AtomicLong(0L),
        val uploadedBytes: AtomicLong = AtomicLong(0L),
        val windowDownloadBytes: AtomicLong = AtomicLong(0L),
        @Volatile var lastWindowSpeedBps: Long = 0L,
        @Volatile var quotaLimitBytes: Long = 0L,
        @Volatile var speedLimitBps: Long = 0L,
        @Volatile var isBlocked: Boolean = false
    )

    private val peersMap = ConcurrentHashMap<String, MutablePeerState>()
    private val activeSocketsByIp = ConcurrentHashMap<String, CopyOnWriteArrayList<Socket>>()
    private val authorizedIps = ConcurrentHashMap.newKeySet<String>()
    private val notifiedNewPeers = ConcurrentHashMap.newKeySet<String>()

    private val totalBytesCounter = AtomicLong(0L)

    private val _ownerState = MutableStateFlow(
        BridgeOwnerUiState(
            ownerDisplayName = Build.MODEL?.takeIf { it.isNotBlank() } ?: "صديقك"
        )
    )
    val ownerState: StateFlow<BridgeOwnerUiState> = _ownerState.asStateFlow()

    private val _friendState = MutableStateFlow(BridgeFriendUiState())
    val friendState: StateFlow<BridgeFriendUiState> = _friendState.asStateFlow()

    @Volatile
    var newPeerListener: ((peerName: String, peerIp: String) -> Unit)? = null

    fun updateRunningStatus(
        isRunning: Boolean,
        isHotspotActive: Boolean,
        hostIp: String,
        statusMessage: String = ""
    ) {
        _ownerState.update { cur ->
            cur.copy(
                isRunning = isRunning,
                isHotspotActive = isHotspotActive,
                hostIp = hostIp,
                statusMessage = statusMessage
            )
        }
    }

    fun updateHotspotSnapshot(isHotspotActive: Boolean, hostIp: String) {
        _ownerState.update { cur ->
            cur.copy(
                isHotspotActive = isHotspotActive,
                hostIp = hostIp
            )
        }
    }

    fun setOwnerDisplayName(name: String) {
        val clean = name.trim().ifBlank { Build.MODEL ?: "صديقك" }
        _ownerState.update { it.copy(ownerDisplayName = clean) }
    }

    fun setPasswordProtection(enabled: Boolean, password: String) {
        authorizedIps.clear()
        _ownerState.update {
            it.copy(
                passwordEnabled = enabled,
                password = password.trim()
            )
        }
    }

    fun setDefaultQuotaBytes(quotaBytes: Long) {
        _ownerState.update { it.copy(defaultQuotaBytes = quotaBytes.coerceAtLeast(0L)) }
        peersMap.values.forEach { peer ->
            if (peer.quotaLimitBytes == 0L || quotaBytes == 0L) {
                peer.quotaLimitBytes = quotaBytes.coerceAtLeast(0L)
            }
        }
        publishSnapshot()
    }

    fun setDefaultSpeedLimitBps(bps: Long) {
        _ownerState.update { it.copy(defaultSpeedLimitBps = bps.coerceAtLeast(0L)) }
        peersMap.values.forEach { peer ->
            peer.speedLimitBps = bps.coerceAtLeast(0L)
        }
        publishSnapshot()
    }

    fun setPeerQuota(ipAddress: String, quotaBytes: Long) {
        peersMap[ipAddress]?.quotaLimitBytes = quotaBytes.coerceAtLeast(0L)
        publishSnapshot()
    }

    fun setPeerSpeedLimit(ipAddress: String, bps: Long) {
        peersMap[ipAddress]?.speedLimitBps = bps.coerceAtLeast(0L)
        publishSnapshot()
    }

    fun disconnectPeer(ipAddress: String) {
        peersMap[ipAddress]?.isBlocked = true
        closePeerSockets(ipAddress)
        publishSnapshot()
    }

    fun allowPeerAgain(ipAddress: String) {
        peersMap[ipAddress]?.isBlocked = false
        publishSnapshot()
    }

    fun isPeerAllowed(ipAddress: String): Boolean {
        val peer = peersMap[ipAddress] ?: return true
        if (peer.isBlocked) return false
        val total = peer.downloadedBytes.get() + peer.uploadedBytes.get()
        if (peer.quotaLimitBytes > 0L && total >= peer.quotaLimitBytes) {
            return false
        }
        return true
    }

    fun isPasswordRequired(): Boolean {
        val st = _ownerState.value
        return st.passwordEnabled && st.password.isNotEmpty()
    }

    fun verifyPassword(candidate: String?, clientIp: String): Boolean {
        val st = _ownerState.value
        if (!st.passwordEnabled || st.password.isEmpty()) return true
        if (clientIp in authorizedIps) return true
        val ok = candidate?.trim() == st.password
        if (ok) {
            authorizedIps.add(clientIp)
        }
        return ok
    }

    fun markIpAuthorized(clientIp: String) {
        if (clientIp.isNotBlank()) {
            authorizedIps.add(clientIp)
        }
    }

    fun isIpAuthorized(clientIp: String): Boolean {
        if (!isPasswordRequired()) return true
        return clientIp in authorizedIps
    }

    fun ensurePeerRegistered(ipAddress: String, hintedDeviceName: String? = null) {
        val cleanIp = ipAddress.trim().removePrefix("/")
        if (cleanIp.isBlank() || cleanIp == "127.0.0.1") return

        val now = System.currentTimeMillis()
        val existing = peersMap[cleanIp]
        if (existing != null) {
            existing.lastActiveAtMs = now
            if (!hintedDeviceName.isNullOrBlank() &&
                existing.deviceName.startsWith("جهاز (")
            ) {
                existing.deviceName = hintedDeviceName.trim().take(32)
            }
            return
        }

        val resolvedName = hintedDeviceName?.trim()?.takeIf { it.isNotBlank() }
            ?: resolveDeviceNameForIp(cleanIp)

        val ownerDefaults = _ownerState.value
        val newEntry = MutablePeerState(
            ipAddress = cleanIp,
            deviceName = resolvedName,
            connectedAtMs = now,
            lastActiveAtMs = now,
            quotaLimitBytes = ownerDefaults.defaultQuotaBytes,
            speedLimitBps = ownerDefaults.defaultSpeedLimitBps
        )
        val prev = peersMap.putIfAbsent(cleanIp, newEntry)
        if (prev == null) {
            if (notifiedNewPeers.add(cleanIp)) {
                newPeerListener?.invoke(resolvedName, cleanIp)
            }
            publishSnapshot()
        }
    }

    fun updatePeerDeviceName(ipAddress: String, deviceName: String) {
        val cleanName = deviceName.trim().take(32)
        if (cleanName.isBlank()) return
        val peer = peersMap[ipAddress] ?: return
        if (peer.deviceName != cleanName) {
            peer.deviceName = cleanName
            publishSnapshot()
        }
    }

    fun recordBytes(ipAddress: String, downloaded: Long = 0L, uploaded: Long = 0L) {
        val peer = peersMap[ipAddress] ?: return
        peer.lastActiveAtMs = System.currentTimeMillis()
        if (downloaded > 0L) {
            peer.downloadedBytes.addAndGet(downloaded)
            peer.windowDownloadBytes.addAndGet(downloaded)
            totalBytesCounter.addAndGet(downloaded)
        }
        if (uploaded > 0L) {
            peer.uploadedBytes.addAndGet(uploaded)
            totalBytesCounter.addAndGet(uploaded)
        }
        val total = peer.downloadedBytes.get() + peer.uploadedBytes.get()
        if (peer.quotaLimitBytes > 0L && total >= peer.quotaLimitBytes) {
            closePeerSockets(ipAddress)
        }
    }

    fun getSpeedLimitBps(ipAddress: String): Long {
        return peersMap[ipAddress]?.speedLimitBps ?: _ownerState.value.defaultSpeedLimitBps
    }

    fun registerActiveSocket(ipAddress: String, socket: Socket) {
        if (ipAddress.isBlank()) return
        val list = activeSocketsByIp.getOrPut(ipAddress) { CopyOnWriteArrayList() }
        list.add(socket)
    }

    fun unregisterActiveSocket(ipAddress: String, socket: Socket) {
        activeSocketsByIp[ipAddress]?.remove(socket)
    }

    fun closePeerSockets(ipAddress: String) {
        activeSocketsByIp[ipAddress]?.let { sockets ->
            for (sock in sockets) {
                runCatching { sock.close() }
            }
            sockets.clear()
        }
    }

    fun tickSpeedsAndPublish() {
        for (peer in peersMap.values) {
            val delta = peer.windowDownloadBytes.getAndSet(0L)
            peer.lastWindowSpeedBps = delta
        }
        publishSnapshot()
    }

    fun publishSnapshot() {
        val list = peersMap.values
            .sortedByDescending { it.lastActiveAtMs }
            .map { p ->
                ConnectedPeerStats(
                    ipAddress = p.ipAddress,
                    deviceName = p.deviceName,
                    connectedAtMs = p.connectedAtMs,
                    lastActiveAtMs = p.lastActiveAtMs,
                    downloadedBytes = p.downloadedBytes.get(),
                    uploadedBytes = p.uploadedBytes.get(),
                    currentDownloadSpeedBps = p.lastWindowSpeedBps,
                    quotaLimitBytes = p.quotaLimitBytes,
                    speedLimitBps = p.speedLimitBps,
                    isBlocked = p.isBlocked
                )
            }
        _ownerState.update { cur ->
            cur.copy(
                totalBytesShared = totalBytesCounter.get(),
                peers = list
            )
        }
    }

    fun resetAll() {
        for (ip in activeSocketsByIp.keys) {
            closePeerSockets(ip)
        }
        activeSocketsByIp.clear()
        peersMap.clear()
        authorizedIps.clear()
        notifiedNewPeers.clear()
        totalBytesCounter.set(0L)
        _ownerState.update { cur ->
            cur.copy(
                isRunning = false,
                totalBytesShared = 0L,
                peers = emptyList(),
                statusMessage = ""
            )
        }
    }

    fun updateFriendState(transform: (BridgeFriendUiState) -> BridgeFriendUiState) {
        _friendState.update(transform)
    }

    private fun resolveDeviceNameForIp(ip: String): String {
        // Attempt ARP table / hostname lookup without network blocking
        runCatching {
            val host = InetAddress.getByName(ip).hostName
            if (!host.isNullOrBlank() && host != ip) {
                return host.substringBefore('.').take(28)
            }
        }
        val macHint = runCatching {
            File("/proc/net/arp").takeIf { it.canRead() }?.useLines { lines ->
                lines.drop(1).firstOrNull { line ->
                    line.trim().startsWith("$ip ")
                }?.trim()?.split(Regex("\\s+"))?.getOrNull(3)
            }
        }.getOrNull()

        return if (!macHint.isNullOrBlank() && macHint != "00:00:00:00:00:00") {
            "جهاز (${ip.substringAfterLast('.')} • ${macHint.takeLast(5).uppercase()})"
        } else {
            "جهاز ($ip)"
        }
    }
}
