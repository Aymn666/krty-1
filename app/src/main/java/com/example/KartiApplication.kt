package com.example

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import com.example.data.local.AppDatabase
import com.example.data.local.CardHistoryRepository
import com.example.data.local.SettingsDataStore
import com.example.service.PortalNetworkMonitor
import com.example.session.LoginAttemptManager
import com.example.session.NetworkSessionRepository
import com.example.session.diagnostics.NetworkSessionShadowDiagnosticStore
import com.example.session.diagnostics.SilentLoginShadowDiagnosticStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class KartiApplication : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val database: AppDatabase by lazy { AppDatabase.getInstance(this) }
    val cardHistoryRepository: CardHistoryRepository by lazy {
        CardHistoryRepository(database.cardHistoryDao())
    }
    val settingsDataStore: SettingsDataStore by lazy { SettingsDataStore(this) }
    val networkSessionRepository: NetworkSessionRepository by lazy {
        NetworkSessionRepository()
    }
    val shadowDiagnosticStore: NetworkSessionShadowDiagnosticStore by lazy {
        NetworkSessionShadowDiagnosticStore.create(applicationContext = this)
    }
    val silentLoginShadowDiagnosticStore: SilentLoginShadowDiagnosticStore by lazy {
        SilentLoginShadowDiagnosticStore.create(applicationContext = this)
    }
    val loginAttemptManager: LoginAttemptManager by lazy {
        LoginAttemptManager()
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
        PortalNetworkMonitor.ensureStarted(this)
        appScope.launch {
            settingsDataStore.settingsFlow
                .map { it.floatingBubbleEnabled }
                .distinctUntilChanged()
                .collect { enabled ->
                    PortalNetworkMonitor.syncBubbleEnabled(this@KartiApplication, enabled)
                }
        }
    }

    private fun createNotificationChannels() {
        val manager = getSystemService(NotificationManager::class.java) ?: return

        val bubbleChannel = NotificationChannel(
            CHANNEL_BUBBLE,
            getString(R.string.channel_bubble_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.channel_bubble_desc)
            setShowBadge(false)
        }

        val scannerChannel = NotificationChannel(
            CHANNEL_SCANNER,
            getString(R.string.channel_scanner_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.channel_scanner_desc)
            setShowBadge(false)
        }

        val portalAlertChannel = NotificationChannel(
            CHANNEL_PORTAL_ALERT,
            getString(R.string.channel_portal_alert_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = getString(R.string.channel_portal_alert_desc)
            setShowBadge(true)
        }

        val bridgeChannel = NotificationChannel(
            CHANNEL_BRIDGE,
            "جسر مشاركة الإنترنت الخارق",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "إبقاء خادم المشاركة وجسر التطبيقات يعملان في الخلفية بدون انقطاع"
            setShowBadge(false)
        }

        manager.createNotificationChannel(bubbleChannel)
        manager.createNotificationChannel(scannerChannel)
        manager.createNotificationChannel(portalAlertChannel)
        manager.createNotificationChannel(bridgeChannel)
    }

    companion object {
        const val CHANNEL_BUBBLE = "karti_bubble_channel"
        const val CHANNEL_SCANNER = "karti_scanner_channel"
        const val CHANNEL_PORTAL_ALERT = "karti_portal_alert_channel"
        const val CHANNEL_BRIDGE = "karti_super_bridge_channel"

        fun fromOrNull(context: Context?): KartiApplication? {
            return (context?.applicationContext as? KartiApplication)
                ?: (context as? KartiApplication)
        }
    }
}
