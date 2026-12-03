package com.example.bridge

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Automatic LAN discovery between Owner and Friend devices on a Wi-Fi Hotspot.
 *
 * Owner side: Periodically emits lightweight UDP discovery beacons on port 47888.
 * Friend side: Probes both the Wi-Fi DHCP gateway HTTP `/api/bridge-info` endpoint AND
 * listens briefly on UDP 47888 so discovery works reliably across all Android hotspot chipsets.
 */
class BridgeDiscoveryBeacon(
    private val context: Context,
    private val proxyPort: Int = DEFAULT_PROXY_PORT,
    private val socksPort: Int = DEFAULT_SOCKS_PORT,
    private val portalPort: Int = DEFAULT_PORTAL_PORT,
    private val dnsPort: Int = DEFAULT_DNS_PORT
) {
    private val running = AtomicBoolean(false)
    private var beaconThread: Thread? = null

    fun start() {
        if (running.get()) return
        running.set(true)
        beaconThread = Thread({
            var sock: DatagramSocket? = null
            try {
                sock = DatagramSocket().apply { broadcast = true }
                val broadcastAddr = InetAddress.getByName("255.255.255.255")
                while (running.get()) {
                    val hostIp = HotspotNetworkDetector.resolveHotspotIp(context)
                    val owner = BridgeTrafficRegistry.ownerState.value
                    val payload = JSONObject().apply {
                        put("service", "karti_super_bridge")
                        put("ownerName", owner.ownerDisplayName)
                        put("hostIp", hostIp)
                        put("proxyPort", proxyPort)
                        put("socksPort", socksPort)
                        put("portalPort", portalPort)
                        put("dnsPort", dnsPort)
                        put("passwordRequired", BridgeTrafficRegistry.isPasswordRequired())
                    }.toString().toByteArray(Charsets.UTF_8)

                    runCatching {
                        sock.send(DatagramPacket(payload, payload.size, broadcastAddr, DISCOVERY_UDP_PORT))
                    }
                    // Also send to subnet broadcast (e.g. 192.168.43.255)
                    val subnetBroadcast = hostIp.substringBeforeLast('.', "")
                        .takeIf { it.isNotBlank() }
                        ?.let { "$it.255" }
                    if (!subnetBroadcast.isNullOrBlank()) {
                        runCatching {
                            val subAddr = InetAddress.getByName(subnetBroadcast)
                            sock.send(DatagramPacket(payload, payload.size, subAddr, DISCOVERY_UDP_PORT))
                        }
                    }

                    Thread.sleep(2_500L)
                }
            } catch (_: Throwable) {
                // Stopped
            } finally {
                runCatching { sock?.close() }
            }
        }, "KartiBridgeBeacon").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running.set(false)
        runCatching { beaconThread?.interrupt() }
        beaconThread = null
    }

    companion object {
        suspend fun discoverNearbyBridge(context: Context): DiscoveredBridge? = withContext(Dispatchers.IO) {
            val gateway = HotspotNetworkDetector.resolveConnectedWifiGatewayIp(context)
            val candidates = listOfNotNull(
                gateway,
                "192.168.43.1",
                "192.168.49.1",
                "192.168.137.1"
            ).distinct()

            coroutineScope {
                val httpProbes = candidates.map { ip ->
                    async { probeBridgeHttp(ip, DEFAULT_PORTAL_PORT) }
                }
                val udpListen = async { listenUdpBeacon(timeoutMs = 1_600) }

                val httpFound = httpProbes.awaitAll().firstOrNull { it != null }
                if (httpFound != null) {
                    udpListen.cancel()
                    return@coroutineScope httpFound
                }
                udpListen.await()
            }
        }

        fun probeBridgeHttp(ip: String, portalPort: Int = DEFAULT_PORTAL_PORT): DiscoveredBridge? {
            var conn: HttpURLConnection? = null
            return try {
                val url = URL("http://$ip:$portalPort/api/bridge-info")
                conn = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 900
                    readTimeout = 900
                    requestMethod = "GET"
                }
                if (conn.responseCode != 200) return null
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                parseDiscoveryJson(body, fallbackIp = ip)
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { conn?.disconnect() }
            }
        }

        private fun listenUdpBeacon(timeoutMs: Int): DiscoveredBridge? {
            var sock: DatagramSocket? = null
            return try {
                sock = DatagramSocket(DISCOVERY_UDP_PORT).apply {
                    reuseAddress = true
                    soTimeout = timeoutMs
                }
                val buf = ByteArray(1024)
                val pkt = DatagramPacket(buf, buf.size)
                sock.receive(pkt)
                val json = String(pkt.data, 0, pkt.length, Charsets.UTF_8)
                parseDiscoveryJson(json, fallbackIp = pkt.address?.hostAddress.orEmpty())
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { sock?.close() }
            }
        }

        fun parseDiscoveryJson(rawJson: String, fallbackIp: String = ""): DiscoveredBridge? {
            return runCatching {
                val obj = JSONObject(rawJson)
                if (obj.optString("service") != "karti_super_bridge") return null
                val host = obj.optString("hostIp").ifBlank { fallbackIp }
                if (host.isBlank()) return null
                DiscoveredBridge(
                    hostIp = host,
                    proxyPort = obj.optInt("proxyPort", DEFAULT_PROXY_PORT),
                    socksPort = obj.optInt("socksPort", DEFAULT_SOCKS_PORT),
                    portalPort = obj.optInt("portalPort", DEFAULT_PORTAL_PORT),
                    dnsPort = obj.optInt("dnsPort", DEFAULT_DNS_PORT),
                    ownerName = obj.optString("ownerName", "صديقك").ifBlank { "صديقك" },
                    passwordRequired = obj.optBoolean("passwordRequired", false)
                )
            }.getOrNull()
        }

        suspend fun authenticateWithBridge(
            hostIp: String,
            portalPort: Int,
            password: String
        ): Boolean = withContext(Dispatchers.IO) {
            var conn: HttpURLConnection? = null
            try {
                val devName = URLEncoder.encode(Build.MODEL ?: "Android", "UTF-8")
                val pwdEnc = URLEncoder.encode(password, "UTF-8")
                val url = URL("http://$hostIp:$portalPort/api/unlock?pwd=$pwdEnc&device=$devName")
                conn = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 2_000
                    readTimeout = 2_000
                    requestMethod = "GET"
                }
                if (conn.responseCode == 200) {
                    val text = conn.inputStream.bufferedReader().use { it.readText() }
                    JSONObject(text).optBoolean("ok", false)
                } else {
                    false
                }
            } catch (_: Throwable) {
                false
            } finally {
                runCatching { conn?.disconnect() }
            }
        }
    }
}
