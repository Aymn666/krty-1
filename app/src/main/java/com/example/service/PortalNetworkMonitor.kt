package com.example.service

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.BuildConfig
import com.example.data.local.LastCardByProviderStore
import com.example.utils.PermissionHelper
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight, standalone monitor dedicated strictly to triggering the floating bubble
 * instantaneously (< 1s) when a captive-portal Wi-Fi network or notification is detected.
 *
 * Completely isolated from [com.example.utils.WifiSignalOptimizer] and NEVER calls WifiManager.startScan().
 * All ConnectivityManager callbacks run on a dedicated background HandlerThread.
 */
object PortalNetworkMonitor {

    private const val TAG_CLOSE = "OverlayBubbleClose"
    private const val FAST_PREFS_NAME = "karti_bubble_fast_prefs"
    private const val KEY_BUBBLE_ENABLED = "floating_bubble_enabled"
    private const val BURST_DEDUPE_MS = 900L
    private const val USER_DISMISS_COOLDOWN_MS = 45_000L

    private val isRegistered = AtomicBoolean(false)
    private var monitorThread: HandlerThread? = null
    private var monitorHandler: Handler? = null
    private var registeredCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var cachedBubbleEnabled: Boolean? = null

    @Volatile
    private var lastTriggerTimeMs: Long = 0L

    @Volatile
    private var lastPortalNetworkId: Long = -1L

    @Volatile
    private var userDismissedTimestampMs: Long = 0L

    @Volatile
    private var dismissedNetworkName: String = ""

    @Volatile
    private var dismissedNetworkHandle: Long = -1L

    fun syncBubbleEnabled(context: Context, enabled: Boolean) {
        cachedBubbleEnabled = enabled
        runCatching {
            context.applicationContext
                .getSharedPreferences(FAST_PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_BUBBLE_ENABLED, enabled)
                .apply()
        }
    }

    fun isBubbleEnabledFast(context: Context): Boolean {
        cachedBubbleEnabled?.let { return it }
        val stored = runCatching {
            context.applicationContext
                .getSharedPreferences(FAST_PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_BUBBLE_ENABLED, true)
        }.getOrDefault(true)
        cachedBubbleEnabled = stored
        return stored
    }

    @JvmOverloads
    fun markUserDismissedCurrentSession(
        context: Context? = null,
        networkName: String = ""
    ) {
        userDismissedTimestampMs = System.currentTimeMillis()
        dismissedNetworkName = LastCardByProviderStore.cleanRawSsid(networkName)
        val activeHandle = context?.let { resolveCurrentWifiNetworkHandle(it) } ?: -1L
        if (activeHandle != -1L) {
            dismissedNetworkHandle = activeHandle
            if (lastPortalNetworkId == -1L) {
                lastPortalNetworkId = activeHandle
            }
        }
    }

    fun clearUserDismissalLock() {
        userDismissedTimestampMs = 0L
        dismissedNetworkName = ""
        dismissedNetworkHandle = -1L
    }

    fun isUserDismissCooldownActive(networkName: String = ""): Boolean {
        val dismissedAt = userDismissedTimestampMs
        if (dismissedAt <= 0L) return false
        val elapsed = System.currentTimeMillis() - dismissedAt
        if (elapsed >= USER_DISMISS_COOLDOWN_MS) return false

        val incomingClean = LastCardByProviderStore.cleanRawSsid(networkName)
        val dismissedClean = dismissedNetworkName
        if (incomingClean.isNotBlank() &&
            dismissedClean.isNotBlank() &&
            !incomingClean.equals(dismissedClean, ignoreCase = true)
        ) {
            return false
        }
        return true
    }

    fun ensureStarted(context: Context) {
        if (isRegistered.get()) return
        val appContext = context.applicationContext
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return

        synchronized(this) {
            if (isRegistered.get()) return

            val thread = HandlerThread("KartiPortalNetThread").apply { start() }
            val handler = Handler(thread.looper)

            val callback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
                    override fun onAvailable(network: Network) {
                        handleWifiAvailableShadow(appContext, network)
                    }

                    override fun onCapabilitiesChanged(
                        network: Network,
                        networkCapabilities: NetworkCapabilities
                    ) {
                        handleWifiCapabilitiesOnBackground(appContext, network, networkCapabilities)
                    }

                    override fun onLost(network: Network) {
                        if (lastPortalNetworkId == network.networkHandle ||
                            dismissedNetworkHandle == network.networkHandle
                        ) {
                            lastPortalNetworkId = -1L
                            clearUserDismissalLock()
                        }
                        NetworkSessionShadowBridge.onNetworkLost(appContext, network)
                    }
                }
            } else {
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        handleWifiAvailableShadow(appContext, network)
                    }

                    override fun onCapabilitiesChanged(
                        network: Network,
                        networkCapabilities: NetworkCapabilities
                    ) {
                        handleWifiCapabilitiesOnBackground(appContext, network, networkCapabilities)
                    }

                    override fun onLost(network: Network) {
                        if (lastPortalNetworkId == network.networkHandle ||
                            dismissedNetworkHandle == network.networkHandle
                        ) {
                            lastPortalNetworkId = -1L
                            clearUserDismissalLock()
                        }
                        NetworkSessionShadowBridge.onNetworkLost(appContext, network)
                    }
                }
            }

            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()

            val ok = runCatching {
                cm.registerNetworkCallback(request, callback, handler)
                true
            }.getOrDefault(false)

            if (ok) {
                monitorThread = thread
                monitorHandler = handler
                registeredCallback = callback
                isRegistered.set(true)
            } else {
                runCatching { thread.quitSafely() }
            }
        }
    }

    private fun handleWifiAvailableShadow(
        appContext: Context,
        network: Network
    ) {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val caps = runCatching { cm?.getNetworkCapabilities(network) }.getOrNull()
        val linkProperties = runCatching { cm?.getLinkProperties(network) }.getOrNull()
        NetworkSessionShadowBridge.onNetworkAvailable(
            context = appContext,
            network = network,
            caps = caps,
            linkProperties = linkProperties
        )
    }

    private fun handleWifiCapabilitiesOnBackground(
        appContext: Context,
        network: Network,
        caps: NetworkCapabilities
    ) {
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return

        try {
            val isCaptivePortal = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
            val isValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            if (!isCaptivePortal || isValidated) {
                if (isValidated && lastPortalNetworkId == network.networkHandle) {
                    lastPortalNetworkId = -1L
                }
                return
            }

            if (CardDispatchCoordinator.silentLoginState.value is SilentLoginState.Success) {
                return
            }

            val passiveSsid = extractPassiveSsid(caps)
            if (passiveSsid.isNotBlank()) {
                CardDispatchCoordinator.updateDetectedNetwork(appContext, passiveSsid)
            }

            val now = System.currentTimeMillis()
            val netHandle = network.networkHandle
            val isSameOrUnsetPortalNetwork =
                (lastPortalNetworkId == netHandle) ||
                (lastPortalNetworkId == -1L) ||
                (dismissedNetworkHandle == netHandle)
            if (isSameOrUnsetPortalNetwork && (now - userDismissedTimestampMs) < USER_DISMISS_COOLDOWN_MS) {
                if (BuildConfig.DEBUG) {
                    Log.d(TAG_CLOSE, "BUBBLE_CLOSE dismissed_by_user")
                }
                return
            }
            lastPortalNetworkId = netHandle

            triggerBubbleImmediately(
                context = appContext,
                networkName = passiveSsid,
                bypassUserDismissCooldown = !isSameOrUnsetPortalNetwork
            )
        } finally {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val linkProperties = runCatching { cm?.getLinkProperties(network) }.getOrNull()
            NetworkSessionShadowBridge.onNetworkCapabilitiesChanged(
                context = appContext,
                network = network,
                caps = caps,
                linkProperties = linkProperties
            )
        }
    }

    fun triggerBubbleFromNotification(
        context: Context,
        networkName: String
    ): Boolean {
        if (isUserDismissCooldownActive(networkName)) {
            if (BuildConfig.DEBUG) {
                Log.d(TAG_CLOSE, "BUBBLE_CLOSE dismissed_by_user")
            }
            return false
        }
        return triggerBubbleImmediately(
            context = context,
            networkName = networkName,
            bypassUserDismissCooldown = false
        )
    }

    private fun triggerBubbleImmediately(
        context: Context,
        networkName: String,
        bypassUserDismissCooldown: Boolean
    ): Boolean {
        val appContext = context.applicationContext
        if (!isBubbleEnabledFast(appContext) || !PermissionHelper.isOverlayGranted(appContext)) {
            return false
        }

        if (!bypassUserDismissCooldown && isUserDismissCooldownActive(networkName)) {
            if (BuildConfig.DEBUG) {
                Log.d(TAG_CLOSE, "BUBBLE_CLOSE dismissed_by_user")
            }
            return false
        }
        val now = System.currentTimeMillis()
        if ((now - lastTriggerTimeMs) < BURST_DEDUPE_MS && CardDispatchCoordinator.isBubbleRunning.value) {
            return true
        }
        lastTriggerTimeMs = now

        val intent = Intent(appContext, OverlayBubbleService::class.java).apply {
            if (networkName.isNotBlank()) {
                putExtra(OverlayBubbleService.EXTRA_NETWORK_NAME, networkName)
            }
        }
        return runCatching {
            ContextCompat.startForegroundService(appContext, intent)
            true
        }.getOrDefault(false)
    }

    private fun resolveCurrentWifiNetworkHandle(context: Context): Long {
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return -1L
        return runCatching {
            @Suppress("DEPRECATION")
            cm.allNetworks.firstOrNull { net ->
                cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            }?.networkHandle ?: -1L
        }.getOrDefault(-1L)
    }

    private fun extractPassiveSsid(caps: NetworkCapabilities): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return ""
        val wifiInfo = caps.transportInfo as? WifiInfo ?: return ""
        return LastCardByProviderStore.cleanRawSsid(wifiInfo.ssid)
    }
}
