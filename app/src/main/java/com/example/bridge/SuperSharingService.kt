package com.example.bridge

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.example.KartiApplication
import com.example.MainActivity
import com.example.R
import com.example.utils.PermissionHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Foreground Service hosting the Super Sharing Bridge on the Owner's device:
 * - LocalProxyEngine (HTTP / HTTPS CONNECT / SOCKS5)
 * - LocalDnsRelay (UDP DNS forwarding & synthesis)
 * - MagicPortalWebServer (Captive Portal HTML + WPAD PAC + API)
 * - BridgeDiscoveryBeacon (LAN broadcast)
 *
 * Runs 100% without root and posts instant notifications when a friend connects.
 */
class SuperSharingService : LifecycleService() {

    private var proxyEngine: LocalProxyEngine? = null
    private var dnsRelay: LocalDnsRelay? = null
    private var portalWebServer: MagicPortalWebServer? = null
    private var discoveryBeacon: BridgeDiscoveryBeacon? = null
    private var tickerJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        startBridgeForeground("جاري تشغيل جسر المشاركة...")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            stopBridgeEverything()
            return START_NOT_STICKY
        }

        if (proxyEngine == null) {
            startServers()
        }
        return START_STICKY
    }

    private fun startServers() {
        BridgeTrafficRegistry.newPeerListener = { peerName, peerIp ->
            notifyNewDeviceConnected(peerName, peerIp)
        }

        val proxy = LocalProxyEngine(this)
        val dns = LocalDnsRelay(this)
        val portal = MagicPortalWebServer(this)
        val beacon = BridgeDiscoveryBeacon(this)

        val proxyStarted = proxy.start()
        val portalStarted = portal.start()
        dns.start()
        beacon.start()

        if (!proxyStarted || !portalStarted) {
            proxy.stop()
            dns.stop()
            portal.stop()
            beacon.stop()
            BridgeTrafficRegistry.updateRunningStatus(
                isRunning = false,
                isHotspotActive = HotspotNetworkDetector.isHotspotActive(this),
                hostIp = HotspotNetworkDetector.resolveHotspotIp(this),
                statusMessage = "تعذر تشغيل خادم البروكسي — تأكد من عدم انشغال البورت 8080/8088"
            )
            stopSelf()
            return
        }

        proxyEngine = proxy
        dnsRelay = dns
        portalWebServer = portal
        discoveryBeacon = beacon

        val hotspotActive = HotspotNetworkDetector.isHotspotActive(this)
        val hostIp = HotspotNetworkDetector.resolveHotspotIp(this)
        BridgeTrafficRegistry.updateRunningStatus(
            isRunning = true,
            isHotspotActive = hotspotActive,
            hostIp = hostIp,
            statusMessage = if (hotspotActive) {
                "البث نشط على $hostIp:$DEFAULT_PROXY_PORT"
            } else {
                "البروكسي جاهز — فعّل نقطة الاتصال (Hotspot) ليستقبل أصدقاؤك الإنترنت"
            }
        )
        startBridgeForeground("نشط: $hostIp:$DEFAULT_PROXY_PORT • 0 أجهزة")

        tickerJob?.cancel()
        tickerJob = lifecycleScope.launch(Dispatchers.IO) {
            var notifTick = 0
            while (isActive) {
                delay(1_000L)
                BridgeTrafficRegistry.tickSpeedsAndPublish()
                val ipNow = HotspotNetworkDetector.resolveHotspotIp(this@SuperSharingService)
                val apNow = HotspotNetworkDetector.isHotspotActive(this@SuperSharingService)
                BridgeTrafficRegistry.updateHotspotSnapshot(apNow, ipNow)

                notifTick++
                if (notifTick % 3 == 0) {
                    val state = BridgeTrafficRegistry.ownerState.value
                    startBridgeForeground(
                        "نشط: ${state.hostIp}:${state.proxyPort} • ${state.activePeerCount} أجهزة • ${BridgeFormatters.formatBytes(state.totalBytesShared)}"
                    )
                }
            }
        }
    }

    private fun startBridgeForeground(summaryText: String) {
        val openAppIntent = PendingIntent.getActivity(
            this,
            510,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            511,
            Intent(this, SuperSharingService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification: Notification = NotificationCompat.Builder(this, KartiApplication.CHANNEL_BRIDGE)
            .setSmallIcon(R.mipmap.ic_launcher_round)
            .setContentTitle("جسر مشاركة الإنترنت الخارق 🚀")
            .setContentText(summaryText)
            .setContentIntent(openAppIntent)
            .addAction(0, "إيقاف المشاركة", stopIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
    }

    @SuppressLint("MissingPermission")
    private fun notifyNewDeviceConnected(peerName: String, peerIp: String) {
        if (!PermissionHelper.isNotificationGranted(this)) return
        val notif = NotificationCompat.Builder(this, KartiApplication.CHANNEL_PORTAL_ALERT)
            .setSmallIcon(R.mipmap.ic_launcher_round)
            .setContentTitle("📱 $peerName اتصل بالمشاركة")
            .setContentText("العنوان: $peerIp — يمكنك التحكم بالسرعة أو فصله من لوحة التحكم الذكية")
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()

        runCatching {
            NotificationManagerCompat.from(this)
                .notify(NEW_PEER_NOTIF_BASE + (peerIp.hashCode() and 0x3FF), notif)
        }
    }

    private fun stopBridgeEverything() {
        tickerJob?.cancel()
        tickerJob = null
        BridgeTrafficRegistry.newPeerListener = null
        proxyEngine?.stop()
        proxyEngine = null
        dnsRelay?.stop()
        dnsRelay = null
        portalWebServer?.stop()
        portalWebServer = null
        discoveryBeacon?.stop()
        discoveryBeacon = null
        BridgeTrafficRegistry.resetAll()
        stopSelf()
    }

    override fun onDestroy() {
        tickerJob?.cancel()
        BridgeTrafficRegistry.newPeerListener = null
        proxyEngine?.stop()
        dnsRelay?.stop()
        portalWebServer?.stop()
        discoveryBeacon?.stop()
        BridgeTrafficRegistry.updateRunningStatus(
            isRunning = false,
            isHotspotActive = HotspotNetworkDetector.isHotspotActive(this),
            hostIp = HotspotNetworkDetector.resolveHotspotIp(this),
            statusMessage = ""
        )
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.example.bridge.ACTION_STOP_BRIDGE"
        private const val NOTIFICATION_ID = 4201
        private const val NEW_PEER_NOTIF_BASE = 4300
    }
}
