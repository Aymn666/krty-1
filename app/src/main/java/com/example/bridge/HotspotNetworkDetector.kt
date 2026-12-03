package com.example.bridge

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Pure Android (non-root) helper that locates:
 * 1. The active local Wi-Fi Hotspot / Tethering IPv4 address (e.g., 192.168.43.1).
 * 2. The active upstream internet Network (Wi-Fi / Cellular) so proxy outbound sockets
 *    always route through the phone's upstream connection with normal TTL.
 */
object HotspotNetworkDetector {

    private val hotspotInterfacePrefixes = listOf(
        "ap0", "wlan1", "wlan2", "swlan0", "softap", "rndis", "usb", "bt-pan"
    )

    fun isHotspotActive(context: Context): Boolean {
        val wifiManager = context.applicationContext
            .getSystemService(Context.WIFI_SERVICE) as? WifiManager
        if (wifiManager != null) {
            val reflectionEnabled = runCatching {
                val method = wifiManager.javaClass.getDeclaredMethod("isWifiApEnabled")
                method.isAccessible = true
                (method.invoke(wifiManager) as? Boolean) == true
            }.getOrDefault(false)
            if (reflectionEnabled) return true
        }
        return findHotspotInterfaceAddress() != null
    }

    fun resolveHotspotIp(context: Context): String {
        findHotspotInterfaceAddress()?.let { return it }
        // Standard Android hotspot gateway fallback
        return DEFAULT_HOTSPOT_IP
    }

    fun findHotspotInterfaceAddress(): String? {
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces() }.getOrNull()
            ?: return null

        var fallbackPrivateAp: String? = null
        while (interfaces.hasMoreElements()) {
            val iface = interfaces.nextElement()
            val up = runCatching { iface.isUp && !iface.isLoopback }.getOrDefault(false)
            if (!up) continue

            val name = iface.name.orEmpty().lowercase()
            val isExplicitHotspotIface = hotspotInterfacePrefixes.any { name.startsWith(it) }

            val addrs = iface.inetAddresses
            while (addrs.hasMoreElements()) {
                val addr = addrs.nextElement()
                if (addr is Inet4Address && !addr.isLoopbackAddress) {
                    val ip = addr.hostAddress ?: continue
                    if (isExplicitHotspotIface) {
                        return ip
                    }
                    if (ip.startsWith("192.168.43.") ||
                        ip.startsWith("192.168.49.") ||
                        ip.startsWith("192.168.137.")
                    ) {
                        fallbackPrivateAp = ip
                    }
                }
            }
        }
        return fallbackPrivateAp
    }

    /**
     * Resolves the best upstream Network (preferring Wi-Fi when available, else Cellular)
     * so proxy outbound sockets connect directly over the phone's internet interface.
     */
    fun findUpstreamInternetNetwork(context: Context): Network? {
        val cm = context.applicationContext
            .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return null

        @Suppress("DEPRECATION")
        val all = cm.allNetworks
        var validatedWifi: Network? = null
        var anyWifi: Network? = null
        var validatedCellular: Network? = null

        for (net in all) {
            val caps = cm.getNetworkCapabilities(net) ?: continue
            // Never route outbound proxy traffic through our own VPN if somehow active
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                if (validated && validatedWifi == null) validatedWifi = net
                if (anyWifi == null) anyWifi = net
            } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                if (validated && validatedCellular == null) validatedCellular = net
            }
        }
        return validatedWifi ?: anyWifi ?: validatedCellular ?: cm.activeNetwork
    }

    /**
     * On Friend's phone, reads the current Wi-Fi DHCP gateway / router IP address,
     * which is the Hotspot Owner's IP address (typically 192.168.43.1 or 192.168.x.1).
     */
    fun resolveConnectedWifiGatewayIp(context: Context): String? {
        val cm = context.applicationContext
            .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return null

        @Suppress("DEPRECATION")
        val all = cm.allNetworks
        for (net in all) {
            val caps = cm.getNetworkCapabilities(net) ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue
            val linkProps = cm.getLinkProperties(net) ?: continue
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val dhcp = linkProps.dhcpServerAddress?.hostAddress
                if (!dhcp.isNullOrBlank() && !dhcp.contains(':')) return dhcp
            }
            for (route in linkProps.routes) {
                val gw = route.gateway
                if (route.isDefaultRoute && gw is Inet4Address && !gw.isLoopbackAddress) {
                    val host = gw.hostAddress
                    if (!host.isNullOrBlank()) return host
                }
            }
        }
        return null
    }

    fun openHotspotSettings(context: Context) {
        val tetherIntent = Intent().apply {
            setClassName("com.android.settings", "com.android.settings.TetherSettings")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val opened = runCatching {
            context.startActivity(tetherIntent)
            true
        }.getOrDefault(false)
        if (!opened) {
            val fallback = Intent(Settings.ACTION_WIRELESS_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(fallback) }
        }
    }
}
