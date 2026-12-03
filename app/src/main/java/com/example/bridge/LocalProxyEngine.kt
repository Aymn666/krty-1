package com.example.bridge

import android.content.Context
import android.util.Base64
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight Local Multi-Protocol Proxy Server (100% No Root).
 *
 * - Listens on HTTP/HTTPS CONNECT port (default 8080, with automatic SOCKS5 protocol
 *   detection on the same port if a client connects with 0x05) AND on a dedicated SOCKS5 port (8081).
 * - Creates fresh upstream TCP sockets bound directly to the Owner's Wi-Fi/Cellular Network so
 *   outbound packets always carry normal phone TTL, bypassing TTL checks, MAC limits, and tethering caps.
 * - Enforces per-peer bandwidth throttling, data quotas, optional password protection, and
 *   instant socket teardown when a peer is disconnected.
 */
class LocalProxyEngine(
    private val context: Context,
    private val httpProxyPort: Int = DEFAULT_PROXY_PORT,
    private val socks5Port: Int = DEFAULT_SOCKS_PORT,
    private val portalPort: Int = DEFAULT_PORTAL_PORT
) {
    private val running = AtomicBoolean(false)
    private var httpServerSocket: ServerSocket? = null
    private var socksServerSocket: ServerSocket? = null
    private var httpAcceptThread: Thread? = null
    private var socksAcceptThread: Thread? = null
    private var workers: ExecutorService? = null

    fun start(): Boolean {
        if (running.get()) return true

        val mainSocket = runCatching {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(httpProxyPort))
            }
        }.getOrNull() ?: return false

        val auxSocksSocket = runCatching {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(socks5Port))
            }
        }.getOrNull()

        httpServerSocket = mainSocket
        socksServerSocket = auxSocksSocket
        workers = Executors.newCachedThreadPool()
        running.set(true)

        httpAcceptThread = Thread({
            acceptLoop(mainSocket, forceSocks5 = false)
        }, "KartiHttpProxyAccept").apply {
            isDaemon = true
            start()
        }

        if (auxSocksSocket != null) {
            socksAcceptThread = Thread({
                acceptLoop(auxSocksSocket, forceSocks5 = true)
            }, "KartiSocks5ProxyAccept").apply {
                isDaemon = true
                start()
            }
        }

        return true
    }

    fun stop() {
        running.set(false)
        runCatching { httpServerSocket?.close() }
        runCatching { socksServerSocket?.close() }
        httpServerSocket = null
        socksServerSocket = null
        runCatching { httpAcceptThread?.interrupt() }
        runCatching { socksAcceptThread?.interrupt() }
        httpAcceptThread = null
        socksAcceptThread = null
        runCatching { workers?.shutdownNow() }
        workers = null
    }

    private fun acceptLoop(server: ServerSocket, forceSocks5: Boolean) {
        while (running.get() && !server.isClosed) {
            try {
                val client = server.accept()
                workers?.execute {
                    handleClientConnection(client, forceSocks5)
                }
            } catch (_: Throwable) {
                if (!running.get()) break
            }
        }
    }

    private fun handleClientConnection(client: Socket, forceSocks5: Boolean) {
        val clientIp = client.inetAddress?.hostAddress.orEmpty().removePrefix("/")
        try {
            client.soTimeout = 30_000
            client.tcpNoDelay = true

            if (clientIp.isNotBlank() && clientIp != "127.0.0.1") {
                BridgeTrafficRegistry.ensurePeerRegistered(clientIp)
                if (!BridgeTrafficRegistry.isPeerAllowed(clientIp)) {
                    runCatching { client.close() }
                    return
                }
            }
            BridgeTrafficRegistry.registerActiveSocket(clientIp, client)

            val bufferedIn = BufferedInputStream(client.getInputStream(), 16 * 1024)
            bufferedIn.mark(4)
            val firstByte = bufferedIn.read()
            if (firstByte == -1) return
            bufferedIn.reset()

            if (forceSocks5 || firstByte == 0x05) {
                handleSocks5Session(client, bufferedIn, client.getOutputStream(), clientIp)
            } else {
                handleHttpProxySession(client, bufferedIn, client.getOutputStream(), clientIp)
            }
        } catch (_: Throwable) {
            // Connection closed cleanly or reset
        } finally {
            BridgeTrafficRegistry.unregisterActiveSocket(clientIp, client)
            runCatching { client.close() }
        }
    }

    private fun handleHttpProxySession(
        client: Socket,
        clientIn: BufferedInputStream,
        clientOut: OutputStream,
        clientIp: String
    ) {
        val headerBytes = readUntilDoubleCrlf(clientIn) ?: return
        val headerStr = headerBytes.toString(Charsets.ISO_8859_1)
        val lines = headerStr.split("\r\n").filter { it.isNotEmpty() }
        if (lines.isEmpty()) return

        val requestLine = lines.first()
        val parts = requestLine.split(" ")
        if (parts.size < 2) return

        val method = parts[0].uppercase()
        val target = parts[1]
        val version = parts.getOrElse(2) { "HTTP/1.1" }

        val headers = LinkedHashMap<String, String>()
        for (i in 1 until lines.size) {
            val line = lines[i]
            val colon = line.indexOf(':')
            if (colon > 0) {
                val key = line.substring(0, colon).trim()
                val value = line.substring(colon + 1).trim()
                headers[key] = value
            }
        }

        // Capture friendly device hint from User-Agent if IP currently has generic label
        val ua = headers.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value
        if (!ua.isNullOrBlank() && clientIp.isNotBlank()) {
            extractDeviceHintFromUa(ua)?.let { hint ->
                BridgeTrafficRegistry.updatePeerDeviceName(clientIp, hint)
            }
        }

        // Serve PAC / Magic Portal convenience directly if hit on proxy port
        if (method == "GET" && (target == "/wpad.dat" || target == "/proxy.pac")) {
            val pacHost = HotspotNetworkDetector.resolveHotspotIp(context)
            val pacBody = MagicPortalWebServer.buildWpadPacScript(pacHost, httpProxyPort)
            val resp = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: application/x-ns-proxy-autoconfig\r\n")
                append("Content-Length: ${pacBody.toByteArray().size}\r\n")
                append("Connection: close\r\n\r\n")
                append(pacBody)
            }
            clientOut.write(resp.toByteArray(Charsets.UTF_8))
            clientOut.flush()
            return
        }

        // Check if peer is blocked or over quota
        if (!BridgeTrafficRegistry.isPeerAllowed(clientIp)) {
            val blockedMsg = "HTTP/1.1 403 Forbidden\r\nContent-Type: text/plain; charset=utf-8\r\nConnection: close\r\n\r\nانتهت حصة البيانات أو تم إيقاف الاتصال من المالك."
            clientOut.write(blockedMsg.toByteArray(Charsets.UTF_8))
            clientOut.flush()
            return
        }

        // Check optional Proxy Password Protection
        if (BridgeTrafficRegistry.isPasswordRequired() && !BridgeTrafficRegistry.isIpAuthorized(clientIp)) {
            val proxyAuth = headers.entries
                .firstOrNull { it.key.equals("Proxy-Authorization", ignoreCase = true) }
                ?.value
            val authorized = validateBasicProxyAuth(proxyAuth, clientIp)
            if (!authorized) {
                val authResp = buildString {
                    append("HTTP/1.1 407 Proxy Authentication Required\r\n")
                    append("Proxy-Authenticate: Basic realm=\"Karti Super Bridge\"\r\n")
                    append("Content-Type: text/html; charset=utf-8\r\n")
                    append("Connection: close\r\n\r\n")
                    append("<html><body dir='rtl'><h3>مطلوب كلمة مرور للمشاركة</h3><p>افتح http://${HotspotNetworkDetector.resolveHotspotIp(context)}:$portalPort لإدخال كلمة المرور.</p></body></html>")
                }
                clientOut.write(authResp.toByteArray(Charsets.UTF_8))
                clientOut.flush()
                return
            }
        }

        if (method == "CONNECT") {
            val (host, port) = parseHostPort(target, 443)
            if (host.isBlank() || port <= 0) return

            val upstream = openUpstreamSocket(host, port)
            if (upstream == null) {
                clientOut.write("HTTP/1.1 502 Bad Gateway\r\nConnection: close\r\n\r\n".toByteArray())
                clientOut.flush()
                return
            }

            BridgeTrafficRegistry.registerActiveSocket(clientIp, upstream)
            try {
                clientOut.write("HTTP/1.1 200 Connection Established\r\nProxy-Agent: Karti-Bridge\r\n\r\n".toByteArray())
                clientOut.flush()
                relayBidirectional(client, clientIn, clientOut, upstream, clientIp)
            } finally {
                BridgeTrafficRegistry.unregisterActiveSocket(clientIp, upstream)
                runCatching { upstream.close() }
            }
        } else {
            // Standard HTTP Proxy request
            val parsedUri = runCatching { URI(target) }.getOrNull()
            val hostHeader = headers.entries.firstOrNull { it.key.equals("Host", ignoreCase = true) }?.value
            val rawHost = parsedUri?.host ?: hostHeader.orEmpty()
            val defaultPort = if (parsedUri?.scheme.equals("https", ignoreCase = true)) 443 else 80
            val (host, port) = parseHostPort(
                if (parsedUri?.port != null && parsedUri.port > 0) "$rawHost:${parsedUri.port}" else rawHost,
                defaultPort
            )
            if (host.isBlank() || port <= 0) return

            val pathAndQuery = buildString {
                val p = parsedUri?.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
                append(p)
                if (!parsedUri?.rawQuery.isNullOrEmpty()) {
                    append('?')
                    append(parsedUri?.rawQuery)
                }
            }.let { computed ->
                if (target.startsWith("/")) target else computed
            }

            val upstream = openUpstreamSocket(host, port)
            if (upstream == null) {
                clientOut.write("HTTP/1.1 502 Bad Gateway\r\nConnection: close\r\n\r\n".toByteArray())
                clientOut.flush()
                return
            }

            BridgeTrafficRegistry.registerActiveSocket(clientIp, upstream)
            try {
                val upOut = upstream.getOutputStream()
                val rewritten = StringBuilder()
                rewritten.append("$method $pathAndQuery $version\r\n")
                var hasConnection = false
                for ((k, v) in headers) {
                    if (k.equals("Proxy-Connection", ignoreCase = true) ||
                        k.equals("Proxy-Authorization", ignoreCase = true)
                    ) {
                        continue
                    }
                    if (k.equals("Connection", ignoreCase = true)) {
                        hasConnection = true
                        rewritten.append("Connection: close\r\n")
                    } else {
                        rewritten.append("$k: $v\r\n")
                    }
                }
                if (!hasConnection) {
                    rewritten.append("Connection: close\r\n")
                }
                rewritten.append("\r\n")

                val outBytes = rewritten.toString().toByteArray(Charsets.ISO_8859_1)
                upOut.write(outBytes)
                upOut.flush()
                BridgeTrafficRegistry.recordBytes(clientIp, uploaded = outBytes.size.toLong())

                relayBidirectional(client, clientIn, clientOut, upstream, clientIp)
            } finally {
                BridgeTrafficRegistry.unregisterActiveSocket(clientIp, upstream)
                runCatching { upstream.close() }
            }
        }
    }

    private fun handleSocks5Session(
        client: Socket,
        clientIn: BufferedInputStream,
        clientOut: OutputStream,
        clientIp: String
    ) {
        val ver = clientIn.read()
        if (ver != 0x05) return
        val nMethods = clientIn.read()
        if (nMethods <= 0) return
        val methods = ByteArray(nMethods)
        if (!readFully(clientIn, methods)) return

        val needAuth = BridgeTrafficRegistry.isPasswordRequired() && !BridgeTrafficRegistry.isIpAuthorized(clientIp)
        if (needAuth) {
            val supportsUserPass = methods.any { it.toInt() == 0x02 }
            if (!supportsUserPass) {
                clientOut.write(byteArrayOf(0x05, 0xFF.toByte()))
                clientOut.flush()
                return
            }
            clientOut.write(byteArrayOf(0x05, 0x02))
            clientOut.flush()

            // RFC 1929 Username/Password subnegotiation
            val authVer = clientIn.read()
            val uLen = clientIn.read()
            if (authVer != 0x01 || uLen < 0) return
            val userBytes = ByteArray(uLen)
            if (!readFully(clientIn, userBytes)) return
            val pLen = clientIn.read()
            if (pLen < 0) return
            val passBytes = ByteArray(pLen)
            if (!readFully(clientIn, passBytes)) return

            val passwordCandidate = String(passBytes, Charsets.UTF_8)
            if (!BridgeTrafficRegistry.verifyPassword(passwordCandidate, clientIp)) {
                clientOut.write(byteArrayOf(0x01, 0x01))
                clientOut.flush()
                return
            }
            clientOut.write(byteArrayOf(0x01, 0x00))
            clientOut.flush()
        } else {
            clientOut.write(byteArrayOf(0x05, 0x00))
            clientOut.flush()
        }

        // Read SOCKS5 request: VER CMD RSV ATYP
        val reqHead = ByteArray(4)
        if (!readFully(clientIn, reqHead)) return
        if (reqHead[0].toInt() != 0x05) return
        val cmd = reqHead[1].toInt() and 0xFF
        val atyp = reqHead[3].toInt() and 0xFF

        val targetHost = when (atyp) {
            0x01 -> {
                val ipv4 = ByteArray(4)
                if (!readFully(clientIn, ipv4)) return
                InetAddress.getByAddress(ipv4).hostAddress.orEmpty()
            }
            0x03 -> {
                val dLen = clientIn.read()
                if (dLen <= 0) return
                val dom = ByteArray(dLen)
                if (!readFully(clientIn, dom)) return
                String(dom, Charsets.UTF_8)
            }
            0x04 -> {
                val ipv6 = ByteArray(16)
                if (!readFully(clientIn, ipv6)) return
                InetAddress.getByAddress(ipv6).hostAddress.orEmpty()
            }
            else -> {
                sendSocksReply(clientOut, 0x08) // Address type not supported
                return
            }
        }

        val portBytes = ByteArray(2)
        if (!readFully(clientIn, portBytes)) return
        val targetPort = ((portBytes[0].toInt() and 0xFF) shl 8) or (portBytes[1].toInt() and 0xFF)

        if (!BridgeTrafficRegistry.isPeerAllowed(clientIp)) {
            sendSocksReply(clientOut, 0x02)
            return
        }

        when (cmd) {
            0x01 -> {
                // TCP CONNECT
                val upstream = openUpstreamSocket(targetHost, targetPort)
                if (upstream == null) {
                    sendSocksReply(clientOut, 0x05) // Connection refused
                    return
                }
                BridgeTrafficRegistry.registerActiveSocket(clientIp, upstream)
                try {
                    sendSocksReply(clientOut, 0x00)
                    relayBidirectional(client, clientIn, clientOut, upstream, clientIp)
                } finally {
                    BridgeTrafficRegistry.unregisterActiveSocket(clientIp, upstream)
                    runCatching { upstream.close() }
                }
            }
            0x03 -> {
                // UDP ASSOCIATE (supports DNS/gaming apps using SOCKS5 UDP relay)
                handleSocks5UdpAssociate(client, clientIn, clientOut, clientIp)
            }
            else -> {
                sendSocksReply(clientOut, 0x07) // Command not supported
            }
        }
    }

    private fun handleSocks5UdpAssociate(
        tcpControlSocket: Socket,
        clientIn: InputStream,
        clientOut: OutputStream,
        clientIp: String
    ) {
        val relayUdp = runCatching { DatagramSocket(0) }.getOrNull()
        if (relayUdp == null) {
            sendSocksReply(clientOut, 0x01)
            return
        }
        try {
            val localIpBytes = InetAddress.getByName(HotspotNetworkDetector.resolveHotspotIp(context)).address
            val localPort = relayUdp.localPort
            val reply = ByteArray(4 + localIpBytes.size + 2)
            reply[0] = 0x05
            reply[1] = 0x00
            reply[2] = 0x00
            reply[3] = if (localIpBytes.size == 4) 0x01 else 0x04
            System.arraycopy(localIpBytes, 0, reply, 4, localIpBytes.size)
            reply[4 + localIpBytes.size] = ((localPort ushr 8) and 0xFF).toByte()
            reply[5 + localIpBytes.size] = (localPort and 0xFF).toByte()
            clientOut.write(reply)
            clientOut.flush()

            val upstreamNet = HotspotNetworkDetector.findUpstreamInternetNetwork(context)
            val upstreamUdp = DatagramSocket().apply {
                soTimeout = 15_000
                upstreamNet?.bindSocket(this)
            }
            relayUdp.soTimeout = 15_000

            var lastClientAddr: InetAddress? = null
            var lastClientPort = -1

            val udpThread = Thread({
                val buf = ByteArray(4096)
                while (!relayUdp.isClosed && !tcpControlSocket.isClosed && BridgeTrafficRegistry.isPeerAllowed(clientIp)) {
                    try {
                        val pkt = DatagramPacket(buf, buf.size)
                        relayUdp.receive(pkt)
                        if (pkt.address.hostAddress == clientIp || lastClientAddr == null) {
                            lastClientAddr = pkt.address
                            lastClientPort = pkt.port
                            // Unwrap SOCKS5 UDP header (RSV RSV FRAG ATYP DST.ADDR DST.PORT DATA)
                            if (pkt.length < 10) continue
                            val atyp = pkt.data[3].toInt() and 0xFF
                            var offset = 4
                            val destAddr: InetAddress = when (atyp) {
                                0x01 -> {
                                    val ip = pkt.data.copyOfRange(offset, offset + 4)
                                    offset += 4
                                    InetAddress.getByAddress(ip)
                                }
                                0x03 -> {
                                    val len = pkt.data[offset].toInt() and 0xFF
                                    offset += 1
                                    val domain = String(pkt.data, offset, len, Charsets.UTF_8)
                                    offset += len
                                    LocalDnsRelay.resolveHostAddress(domain, upstreamNet) ?: continue
                                }
                                else -> continue
                            }
                            val destPort = ((pkt.data[offset].toInt() and 0xFF) shl 8) or (pkt.data[offset + 1].toInt() and 0xFF)
                            offset += 2
                            val payloadLen = pkt.length - offset
                            if (payloadLen > 0) {
                                val outPkt = DatagramPacket(pkt.data, offset, payloadLen, destAddr, destPort)
                                upstreamUdp.send(outPkt)
                                BridgeTrafficRegistry.recordBytes(clientIp, uploaded = payloadLen.toLong())
                            }
                        }
                    } catch (_: Throwable) {
                        if (tcpControlSocket.isClosed) break
                    }
                }
            }, "KartiSocksUdpIn").apply {
                isDaemon = true
                start()
            }

            val upBuf = ByteArray(4096)
            val upThread = Thread({
                while (!upstreamUdp.isClosed && !tcpControlSocket.isClosed && BridgeTrafficRegistry.isPeerAllowed(clientIp)) {
                    try {
                        val pkt = DatagramPacket(upBuf, upBuf.size)
                        upstreamUdp.receive(pkt)
                        val cAddr = lastClientAddr ?: continue
                        if (lastClientPort <= 0) continue
                        val srcIp = (pkt.address as? Inet4Address)?.address ?: continue
                        val wrapped = ByteArray(10 + pkt.length)
                        wrapped[3] = 0x01
                        System.arraycopy(srcIp, 0, wrapped, 4, 4)
                        wrapped[8] = ((pkt.port ushr 8) and 0xFF).toByte()
                        wrapped[9] = (pkt.port and 0xFF).toByte()
                        System.arraycopy(pkt.data, 0, wrapped, 10, pkt.length)
                        relayUdp.send(DatagramPacket(wrapped, wrapped.size, cAddr, lastClientPort))
                        BridgeTrafficRegistry.recordBytes(clientIp, downloaded = pkt.length.toLong())
                    } catch (_: Throwable) {
                        if (tcpControlSocket.isClosed) break
                    }
                }
            }, "KartiSocksUdpOut").apply {
                isDaemon = true
                start()
            }

            // Hold until TCP control channel closes
            val drain = ByteArray(64)
            while (clientIn.read(drain) != -1 && BridgeTrafficRegistry.isPeerAllowed(clientIp)) {
                // Keep alive
            }
            runCatching { upstreamUdp.close() }
            runCatching { relayUdp.close() }
            runCatching { udpThread.interrupt() }
            runCatching { upThread.interrupt() }
        } catch (_: Throwable) {
            runCatching { relayUdp.close() }
        }
    }

    private fun openUpstreamSocket(host: String, port: Int): Socket? {
        val upstreamNet = HotspotNetworkDetector.findUpstreamInternetNetwork(context)
        val resolvedAddr = LocalDnsRelay.resolveHostAddress(host, upstreamNet)
            ?: runCatching { InetAddress.getByName(host) }.getOrNull()
            ?: return null

        val socket = runCatching {
            upstreamNet?.socketFactory?.createSocket() ?: Socket()
        }.getOrNull() ?: return null

        return runCatching {
            socket.tcpNoDelay = true
            socket.soTimeout = 45_000
            socket.connect(InetSocketAddress(resolvedAddr, port), 10_000)
            socket
        }.getOrNull() ?: run {
            runCatching { socket.close() }
            null
        }
    }

    private fun relayBidirectional(
        client: Socket,
        clientIn: InputStream,
        clientOut: OutputStream,
        upstream: Socket,
        clientIp: String
    ) {
        val upIn = upstream.getInputStream()
        val upOut = upstream.getOutputStream()

        // Pump client -> upstream in worker thread
        val uploadFuture = workers?.submit {
            val buf = ByteArray(16 * 1024)
            try {
                while (running.get() && !client.isClosed && !upstream.isClosed && BridgeTrafficRegistry.isPeerAllowed(clientIp)) {
                    val read = clientIn.read(buf)
                    if (read == -1) break
                    upOut.write(buf, 0, read)
                    upOut.flush()
                    BridgeTrafficRegistry.recordBytes(clientIp, uploaded = read.toLong())
                }
            } catch (_: Throwable) {
            } finally {
                runCatching { upstream.shutdownOutput() }
            }
        }

        // Pump upstream -> client on current thread with smooth bandwidth throttling
        val downBuf = ByteArray(16 * 1024)
        var windowStartMs = System.currentTimeMillis()
        var windowBytes = 0L
        try {
            while (running.get() && !client.isClosed && !upstream.isClosed && BridgeTrafficRegistry.isPeerAllowed(clientIp)) {
                val read = upIn.read(downBuf)
                if (read == -1) break
                clientOut.write(downBuf, 0, read)
                clientOut.flush()
                BridgeTrafficRegistry.recordBytes(clientIp, downloaded = read.toLong())

                val maxBps = BridgeTrafficRegistry.getSpeedLimitBps(clientIp)
                if (maxBps > 0L) {
                    windowBytes += read.toLong()
                    val elapsedMs = (System.currentTimeMillis() - windowStartMs).coerceAtLeast(1L)
                    val targetMs = (windowBytes * 1000L) / maxBps
                    if (targetMs > elapsedMs) {
                        val sleepMs = (targetMs - elapsedMs).coerceAtMost(400L)
                        if (sleepMs > 2L) Thread.sleep(sleepMs)
                    }
                    if (elapsedMs >= 1000L) {
                        windowStartMs = System.currentTimeMillis()
                        windowBytes = 0L
                    }
                }
            }
        } catch (_: Throwable) {
        } finally {
            runCatching { client.shutdownOutput() }
            uploadFuture?.cancel(false)
        }
    }

    private fun validateBasicProxyAuth(headerVal: String?, clientIp: String): Boolean {
        if (headerVal.isNullOrBlank()) return false
        val encoded = headerVal.removePrefix("Basic ").removePrefix("basic ").trim()
        val decoded = runCatching {
            String(Base64.decode(encoded, Base64.DEFAULT), Charsets.UTF_8)
        }.getOrNull() ?: return false
        val pass = decoded.substringAfter(':', decoded)
        return BridgeTrafficRegistry.verifyPassword(pass, clientIp)
    }

    private fun sendSocksReply(out: OutputStream, status: Int) {
        val resp = byteArrayOf(
            0x05,
            status.toByte(),
            0x00,
            0x01,
            0x00, 0x00, 0x00, 0x00,
            0x00, 0x00
        )
        out.write(resp)
        out.flush()
    }

    private fun readUntilDoubleCrlf(input: BufferedInputStream): ByteArray? {
        val out = ByteArrayOutputStream(1024)
        var state = 0
        while (out.size() < 32 * 1024) {
            val b = input.read()
            if (b == -1) return if (out.size() > 0) out.toByteArray() else null
            out.write(b)
            state = when (state) {
                0 -> if (b == '\r'.code) 1 else 0
                1 -> if (b == '\n'.code) 2 else if (b == '\r'.code) 1 else 0
                2 -> if (b == '\r'.code) 3 else 0
                3 -> if (b == '\n'.code) return out.toByteArray() else 0
                else -> 0
            }
        }
        return out.toByteArray()
    }

    private fun readFully(input: InputStream, dest: ByteArray): Boolean {
        var offset = 0
        while (offset < dest.size) {
            val r = input.read(dest, offset, dest.size - offset)
            if (r < 0) return false
            offset += r
        }
        return true
    }

    private fun parseHostPort(raw: String, defaultPort: Int): Pair<String, Int> {
        val cleaned = raw.trim()
        if (cleaned.startsWith("[")) {
            val closeBracket = cleaned.indexOf(']')
            if (closeBracket > 0) {
                val host = cleaned.substring(1, closeBracket)
                val port = cleaned.substring(closeBracket + 1).removePrefix(":").toIntOrNull() ?: defaultPort
                return host to port
            }
        }
        val colon = cleaned.lastIndexOf(':')
        if (colon > 0) {
            val host = cleaned.substring(0, colon).trim()
            val port = cleaned.substring(colon + 1).toIntOrNull() ?: defaultPort
            return host to port
        }
        return cleaned to defaultPort
    }

    private fun extractDeviceHintFromUa(ua: String): String? {
        val androidModel = Regex("""Android\s+[^;)]+;\s*([^;)]+)""")
            .find(ua)
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
            ?.takeIf { it.length in 2..28 && !it.equals("K", ignoreCase = true) }
        if (androidModel != null) return "جهاز $androidModel"
        if (ua.contains("iPhone", ignoreCase = true)) return "جهاز iPhone"
        if (ua.contains("iPad", ignoreCase = true)) return "جهاز iPad"
        if (ua.contains("Windows", ignoreCase = true)) return "كمبيوتر Windows"
        return null
    }
}
