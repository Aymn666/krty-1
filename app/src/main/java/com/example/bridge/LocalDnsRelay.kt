package com.example.bridge

import android.content.Context
import android.net.Network
import kotlinx.coroutines.CancellationException
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Local non-root UDP DNS Relay (default port 8053).
 * Resolves DNS queries from connected peers (or Friend's VPN bridge) over the Owner phone's
 * upstream internet interface, with an automatic fallback that synthesizes valid DNS A-record
 * responses via upstream Network.getAllByName() if upstream UDP/53 is restricted.
 */
class LocalDnsRelay(
    private val context: Context,
    private val listenPort: Int = DEFAULT_DNS_PORT
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: DatagramSocket? = null
    private var acceptThread: Thread? = null
    private var workers: ExecutorService? = null

    fun start(): Boolean {
        if (running.get()) return true
        val socket = runCatching {
            DatagramSocket(listenPort).apply {
                reuseAddress = true
            }
        }.getOrNull() ?: return false

        serverSocket = socket
        workers = Executors.newCachedThreadPool()
        running.set(true)

        acceptThread = Thread({
            val buf = ByteArray(2048)
            while (running.get() && !socket.isClosed) {
                try {
                    val packet = DatagramPacket(buf, buf.size)
                    socket.receive(packet)
                    val copy = packet.data.copyOfRange(0, packet.length)
                    val clientAddr = packet.address
                    val clientPort = packet.port
                    workers?.execute {
                        handleDnsPacket(socket, copy, clientAddr, clientPort)
                    }
                } catch (_: Throwable) {
                    if (!running.get()) break
                }
            }
        }, "KartiLocalDnsRelay").apply {
            isDaemon = true
            start()
        }
        return true
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        runCatching { acceptThread?.interrupt() }
        acceptThread = null
        runCatching { workers?.shutdownNow() }
        workers = null
    }

    private fun handleDnsPacket(
        serverSock: DatagramSocket,
        queryBytes: ByteArray,
        clientAddr: InetAddress,
        clientPort: Int
    ) {
        val clientIp = clientAddr.hostAddress.orEmpty()
        if (clientIp.isNotBlank() && clientIp != "127.0.0.1") {
            BridgeTrafficRegistry.ensurePeerRegistered(clientIp)
            if (!BridgeTrafficRegistry.isPeerAllowed(clientIp)) return
        }

        val upstreamNet = HotspotNetworkDetector.findUpstreamInternetNetwork(context)
        val rawUpstreamReply = forwardRawDnsQuery(queryBytes, upstreamNet)
        val replyBytes = rawUpstreamReply ?: synthesizeLocalDnsReply(queryBytes, upstreamNet) ?: return

        runCatching {
            val resp = DatagramPacket(replyBytes, replyBytes.size, clientAddr, clientPort)
            serverSock.send(resp)
            if (clientIp.isNotBlank() && clientIp != "127.0.0.1") {
                BridgeTrafficRegistry.recordBytes(
                    ipAddress = clientIp,
                    downloaded = replyBytes.size.toLong(),
                    uploaded = queryBytes.size.toLong()
                )
            }
        }
    }

    companion object {
        private val UPSTREAM_DNS_SERVERS = listOf("8.8.8.8", "1.1.1.1")

        fun forwardRawDnsQuery(queryBytes: ByteArray, upstreamNet: Network?): ByteArray? {
            if (queryBytes.size < 12) return null
            for (dnsIp in UPSTREAM_DNS_SERVERS) {
                var sock: DatagramSocket? = null
                try {
                    sock = DatagramSocket()
                    sock.soTimeout = 2500
                    upstreamNet?.bindSocket(sock)
                    val dnsAddr = InetAddress.getByName(dnsIp)
                    sock.send(DatagramPacket(queryBytes, queryBytes.size, dnsAddr, 53))
                    val respBuf = ByteArray(2048)
                    val respPacket = DatagramPacket(respBuf, respBuf.size)
                    sock.receive(respPacket)
                    if (respPacket.length >= 12) {
                        return respPacket.data.copyOfRange(0, respPacket.length)
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Try next DNS server or fallback synthesizer
                } finally {
                    runCatching { sock?.close() }
                }
            }
            return null
        }

        fun resolveHostAddress(host: String, upstreamNet: Network?): InetAddress? {
            return runCatching {
                if (upstreamNet != null) {
                    val all = upstreamNet.getAllByName(host)
                    all.firstOrNull { it is Inet4Address } ?: all.firstOrNull()
                } else {
                    val all = InetAddress.getAllByName(host)
                    all.firstOrNull { it is Inet4Address } ?: all.firstOrNull()
                }
            }.getOrNull()
        }

        fun extractQueryDomain(queryBytes: ByteArray): String? {
            if (queryBytes.size < 13) return null
            val labels = mutableListOf<String>()
            var idx = 12
            while (idx < queryBytes.size) {
                val len = queryBytes[idx].toInt() and 0xFF
                if (len == 0) break
                if ((len and 0xC0) != 0) return null
                idx++
                if (idx + len > queryBytes.size) return null
                labels.add(String(queryBytes, idx, len, Charsets.UTF_8))
                idx += len
            }
            return if (labels.isEmpty()) null else labels.joinToString(".")
        }

        fun synthesizeLocalDnsReply(queryBytes: ByteArray, upstreamNet: Network?): ByteArray? {
            if (queryBytes.size < 17) return null
            val domain = extractQueryDomain(queryBytes) ?: return null
            val resolved = resolveHostAddress(domain, upstreamNet) as? Inet4Address ?: return null

            // Find end of Question section (QNAME terminator 0x00 + 2 bytes QTYPE + 2 bytes QCLASS)
            var qEnd = 12
            while (qEnd < queryBytes.size) {
                val len = queryBytes[qEnd].toInt() and 0xFF
                if (len == 0) {
                    qEnd += 1
                    break
                }
                qEnd += 1 + len
            }
            if (qEnd + 4 > queryBytes.size) return null
            val questionEnd = qEnd + 4

            val out = ByteArrayOutputStream(questionEnd + 16)
            // Transaction ID
            out.write(queryBytes[0].toInt())
            out.write(queryBytes[1].toInt())
            // Flags: Standard response, No error (0x81 0x80)
            out.write(0x81)
            out.write(0x80)
            // QDCOUNT = 1, ANCOUNT = 1, NSCOUNT = 0, ARCOUNT = 0
            out.write(0x00); out.write(0x01)
            out.write(0x00); out.write(0x01)
            out.write(0x00); out.write(0x00)
            out.write(0x00); out.write(0x00)
            // Copy Question verbatim
            out.write(queryBytes, 12, questionEnd - 12)
            // Answer: Pointer to QNAME at offset 12 (0xC0 0x0C)
            out.write(0xC0); out.write(0x0C)
            // Type A (0x00 0x01), Class IN (0x00 0x01)
            out.write(0x00); out.write(0x01)
            out.write(0x00); out.write(0x01)
            // TTL = 120s
            out.write(0x00); out.write(0x00); out.write(0x00); out.write(0x78)
            // RDLENGTH = 4, RDATA = IPv4 bytes
            out.write(0x00); out.write(0x04)
            out.write(resolved.address)
            return out.toByteArray()
        }
    }
}
