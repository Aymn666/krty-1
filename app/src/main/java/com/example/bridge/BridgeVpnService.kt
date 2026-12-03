package com.example.bridge

import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ProxyInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.example.KartiApplication
import com.example.MainActivity
import com.example.R
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/**
 * Component 3: Non-Root VpnService Bridge on Friend's Phone.
 *
 * Bridges ALL apps (games, social media, messengers, browsers) through the Owner phone's
 * Super Sharing Proxy without root:
 * - Sets system HTTP Proxy on Android 10+ via VpnService.Builder.setHttpProxy
 * - Relays DNS queries through the Owner's LocalDnsRelay (port 8053)
 * - Relays raw TCP connections across the TUN interface through the Owner's SOCKS5 server (port 8081/8080)
 * - Excludes this app package via addDisallowedApplication to prevent routing loops.
 */
class BridgeVpnService : VpnService() {

    private var tunInterface: ParcelFileDescriptor? = null
    private val running = AtomicBoolean(false)
    private var tunReadThread: Thread? = null
    private var workers: ExecutorService? = null
    private val writeLock = Any()

    private val tcpSessions = ConcurrentHashMap<SessionKey, TcpSession>()
    private val totalBytes = AtomicLong(0L)

    @Volatile private var ownerHost: String = DEFAULT_HOTSPOT_IP
    @Volatile private var ownerHttpPort: Int = DEFAULT_PROXY_PORT
    @Volatile private var ownerSocksPort: Int = DEFAULT_SOCKS_PORT
    @Volatile private var ownerDnsPort: Int = DEFAULT_DNS_PORT
    @Volatile private var bridgePassword: String = ""

    private data class SessionKey(
        val srcIpInt: Int,
        val srcPort: Int,
        val dstIpInt: Int,
        val dstPort: Int
    )

    private inner class TcpSession(
        val key: SessionKey,
        val clientSrcIpBytes: ByteArray,
        val clientDstIpBytes: ByteArray,
        clientIsn: Long
    ) {
        val serverIsn: Long = Random.nextLong(100_000L, 0x7FFF_FFFFL)
        @Volatile var clientNextSeq: Long = (clientIsn + 1L) and 0xFFFFFFFFL
        @Volatile var serverSeq: Long = (serverIsn + 1L) and 0xFFFFFFFFL
        @Volatile var closed: Boolean = false
        var socksSocket: Socket? = null
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopVpnSession()
            return START_NOT_STICKY
        }

        ownerHost = intent?.getStringExtra(EXTRA_HOST_IP)?.ifBlank { DEFAULT_HOTSPOT_IP } ?: DEFAULT_HOTSPOT_IP
        ownerHttpPort = intent?.getIntExtra(EXTRA_PROXY_PORT, DEFAULT_PROXY_PORT) ?: DEFAULT_PROXY_PORT
        ownerSocksPort = intent?.getIntExtra(EXTRA_SOCKS_PORT, DEFAULT_SOCKS_PORT) ?: DEFAULT_SOCKS_PORT
        ownerDnsPort = intent?.getIntExtra(EXTRA_DNS_PORT, DEFAULT_DNS_PORT) ?: DEFAULT_DNS_PORT
        bridgePassword = intent?.getStringExtra(EXTRA_PASSWORD).orEmpty()

        startVpnForeground("جاري تفعيل جسر التطبيقات على $ownerHost...")
        startVpnSession()
        return START_STICKY
    }

    private fun startVpnSession() {
        if (running.get()) {
            stopVpnSession(stopServiceAfter = false)
        }

        val builder = Builder()
            .setSession("Karti Super Sharing VPN")
            .addAddress("10.88.0.2", 32)
            .addRoute("0.0.0.0", 0)
            .addDnsServer("8.8.8.8")
            .setMtu(1400)

        runCatching { builder.addDisallowedApplication(packageName) }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                builder.setHttpProxy(ProxyInfo.buildDirectProxy(ownerHost, ownerHttpPort))
            }
        }

        val pfd = runCatching { builder.establish() }.getOrNull()
        if (pfd == null) {
            BridgeTrafficRegistry.updateFriendState {
                it.copy(
                    isVpnConnecting = false,
                    isVpnConnected = false,
                    errorMessage = "تعذر تشغيل واجهة VPN — تأكد من قبول صلاحية VPN من النظام."
                )
            }
            stopSelf()
            return
        }

        tunInterface = pfd
        totalBytes.set(0L)
        workers = Executors.newCachedThreadPool()
        running.set(true)

        BridgeTrafficRegistry.updateFriendState {
            it.copy(
                isVpnConnecting = false,
                isVpnConnected = true,
                vpnBytesTransferred = 0L,
                errorMessage = "",
                statusMessage = "✅ متصل بجسر التطبيقات عبر $ownerHost"
            )
        }
        startVpnForeground("متصل بكل التطبيقات عبر $ownerHost")

        val tunIn = FileInputStream(pfd.fileDescriptor)
        val tunOut = FileOutputStream(pfd.fileDescriptor)

        tunReadThread = Thread({
            val packetBuf = ByteArray(4096)
            while (running.get()) {
                try {
                    val len = tunIn.read(packetBuf)
                    if (len <= 0) continue
                    val packet = packetBuf.copyOfRange(0, len)
                    handleOutgoingTunPacket(packet, tunOut)
                } catch (_: Throwable) {
                    if (!running.get()) break
                }
            }
        }, "KartiVpnTunLoop").apply {
            isDaemon = true
            start()
        }
    }

    private fun handleOutgoingTunPacket(packet: ByteArray, tunOut: FileOutputStream) {
        if (packet.size < 20) return
        val version = (packet[0].toInt() ushr 4) and 0x0F
        if (version != 4) return

        val ihl = (packet[0].toInt() and 0x0F) * 4
        if (ihl < 20 || packet.size < ihl) return
        val protocol = packet[9].toInt() and 0xFF
        val srcIpBytes = packet.copyOfRange(12, 16)
        val dstIpBytes = packet.copyOfRange(16, 20)

        // Never loop packets already destined to the local hotspot proxy host inside TUN
        val dstAddrStr = runCatching { InetAddress.getByAddress(dstIpBytes).hostAddress }.getOrNull()
        if (dstAddrStr == ownerHost) return

        when (protocol) {
            17 -> handleUdpPacket(packet, ihl, srcIpBytes, dstIpBytes, tunOut)
            6 -> handleTcpPacket(packet, ihl, srcIpBytes, dstIpBytes, tunOut)
        }
    }

    private fun handleUdpPacket(
        packet: ByteArray,
        ihl: Int,
        srcIpBytes: ByteArray,
        dstIpBytes: ByteArray,
        tunOut: FileOutputStream
    ) {
        if (packet.size < ihl + 8) return
        val srcPort = readU16(packet, ihl)
        val dstPort = readU16(packet, ihl + 2)
        val payloadOffset = ihl + 8
        val payloadLen = (packet.size - payloadOffset).coerceAtLeast(0)
        if (payloadLen == 0) return
        val payload = packet.copyOfRange(payloadOffset, payloadOffset + payloadLen)

        if (dstPort == 53) {
            workers?.execute {
                relayDnsOverOwner(payload, srcIpBytes, srcPort, dstIpBytes, dstPort, tunOut)
            }
        }
    }

    private fun relayDnsOverOwner(
        dnsQuery: ByteArray,
        clientIp: ByteArray,
        clientPort: Int,
        dnsServerIp: ByteArray,
        dnsServerPort: Int,
        tunOut: FileOutputStream
    ) {
        var sock: DatagramSocket? = null
        try {
            sock = DatagramSocket()
            protect(sock)
            sock.soTimeout = 3_000
            val ownerAddr = InetAddress.getByName(ownerHost)
            sock.send(DatagramPacket(dnsQuery, dnsQuery.size, ownerAddr, ownerDnsPort))

            val respBuf = ByteArray(2048)
            val respPkt = DatagramPacket(respBuf, respBuf.size)
            sock.receive(respPkt)
            if (respPkt.length >= 12) {
                val reply = respPkt.data.copyOfRange(0, respPkt.length)
                val ipPacket = buildIpv4UdpPacket(
                    srcIp = dnsServerIp,
                    dstIp = clientIp,
                    srcPort = dnsServerPort,
                    dstPort = clientPort,
                    payload = reply
                )
                writeToTun(tunOut, ipPacket)
                recordVpnBytes(reply.size.toLong())
            }
        } catch (_: Throwable) {
            // Silently ignore transient DNS timeout
        } finally {
            runCatching { sock?.close() }
        }
    }

    private fun handleTcpPacket(
        packet: ByteArray,
        ihl: Int,
        srcIpBytes: ByteArray,
        dstIpBytes: ByteArray,
        tunOut: FileOutputStream
    ) {
        if (packet.size < ihl + 20) return
        val srcPort = readU16(packet, ihl)
        val dstPort = readU16(packet, ihl + 2)
        val seq = readU32(packet, ihl + 4)
        val dataOffset = ((packet[ihl + 12].toInt() ushr 4) and 0x0F) * 4
        if (dataOffset < 20 || packet.size < ihl + dataOffset) return
        val flags = packet[ihl + 13].toInt() and 0xFF

        val isSyn = (flags and 0x02) != 0
        val isAck = (flags and 0x10) != 0
        val isFin = (flags and 0x01) != 0
        val isRst = (flags and 0x04) != 0

        val key = SessionKey(
            srcIpInt = bytesToInt(srcIpBytes),
            srcPort = srcPort,
            dstIpInt = bytesToInt(dstIpBytes),
            dstPort = dstPort
        )

        val payloadStart = ihl + dataOffset
        val payloadLen = (packet.size - payloadStart).coerceAtLeast(0)

        if (isSyn && !isAck) {
            // New TCP connection -> open SOCKS5 tunnel to Owner
            tcpSessions.remove(key)?.let { old ->
                old.closed = true
                runCatching { old.socksSocket?.close() }
            }
            val session = TcpSession(
                key = key,
                clientSrcIpBytes = srcIpBytes,
                clientDstIpBytes = dstIpBytes,
                clientIsn = seq
            )
            tcpSessions[key] = session

            workers?.execute {
                establishSocks5ForTcpSession(session, tunOut)
            }
            return
        }

        val session = tcpSessions[key] ?: return
        if (isRst) {
            closeTcpSession(session)
            return
        }

        if (payloadLen > 0 && !session.closed) {
            val payload = packet.copyOfRange(payloadStart, payloadStart + payloadLen)
            val expectedSeq = session.clientNextSeq
            if (seq == expectedSeq) {
                session.clientNextSeq = (seq + payloadLen.toLong()) and 0xFFFFFFFFL
                val sock = session.socksSocket
                if (sock != null && !sock.isClosed) {
                    workers?.execute {
                        try {
                            sock.getOutputStream().write(payload)
                            sock.getOutputStream().flush()
                            recordVpnBytes(payload.size.toLong())
                        } catch (_: Throwable) {
                            sendRstToTun(session, tunOut)
                            closeTcpSession(session)
                        }
                    }
                }
                val ackPkt = buildIpv4TcpPacket(
                    srcIp = session.clientDstIpBytes,
                    dstIp = session.clientSrcIpBytes,
                    srcPort = session.key.dstPort,
                    dstPort = session.key.srcPort,
                    seq = session.serverSeq,
                    ack = session.clientNextSeq,
                    flags = 0x10,
                    payload = ByteArray(0)
                )
                writeToTun(tunOut, ackPkt)
            }
        }

        if (isFin && !session.closed) {
            session.clientNextSeq = (session.clientNextSeq + 1L) and 0xFFFFFFFFL
            val finAck = buildIpv4TcpPacket(
                srcIp = session.clientDstIpBytes,
                dstIp = session.clientSrcIpBytes,
                srcPort = session.key.dstPort,
                dstPort = session.key.srcPort,
                seq = session.serverSeq,
                ack = session.clientNextSeq,
                flags = 0x11, // FIN + ACK
                payload = ByteArray(0)
            )
            writeToTun(tunOut, finAck)
            closeTcpSession(session)
        }
    }

    private fun establishSocks5ForTcpSession(session: TcpSession, tunOut: FileOutputStream) {
        var sock: Socket? = null
        try {
            sock = Socket()
            protect(sock)
            sock.tcpNoDelay = true
            sock.soTimeout = 45_000
            sock.connect(InetSocketAddress(ownerHost, ownerSocksPort), 5_000)

            val out = sock.getOutputStream()
            val inp = sock.getInputStream()

            // Greeting: support No Auth (0x00) and User/Pass (0x02)
            if (bridgePassword.isNotBlank()) {
                out.write(byteArrayOf(0x05, 0x02, 0x00, 0x02))
            } else {
                out.write(byteArrayOf(0x05, 0x01, 0x00))
            }
            out.flush()

            val methodResp = ByteArray(2)
            if (!readFully(inp, methodResp) || methodResp[0].toInt() != 0x05) {
                throw IllegalStateException("SOCKS5 greeting failed")
            }
            val chosenMethod = methodResp[1].toInt() and 0xFF
            if (chosenMethod == 0x02) {
                val passBytes = bridgePassword.toByteArray(Charsets.UTF_8)
                val userBytes = "friend".toByteArray(Charsets.UTF_8)
                val authPkt = ByteArray(3 + userBytes.size + passBytes.size)
                authPkt[0] = 0x01
                authPkt[1] = userBytes.size.toByte()
                System.arraycopy(userBytes, 0, authPkt, 2, userBytes.size)
                authPkt[2 + userBytes.size] = passBytes.size.toByte()
                System.arraycopy(passBytes, 0, authPkt, 3 + userBytes.size, passBytes.size)
                out.write(authPkt)
                out.flush()
                val authResp = ByteArray(2)
                if (!readFully(inp, authResp) || authResp[1].toInt() != 0x00) {
                    throw IllegalStateException("SOCKS5 password rejected")
                }
            } else if (chosenMethod != 0x00) {
                throw IllegalStateException("SOCKS5 method unsupported: $chosenMethod")
            }

            // CONNECT IPv4 request
            val req = ByteArray(10)
            req[0] = 0x05
            req[1] = 0x01
            req[2] = 0x00
            req[3] = 0x01
            System.arraycopy(session.clientDstIpBytes, 0, req, 4, 4)
            req[8] = ((session.key.dstPort ushr 8) and 0xFF).toByte()
            req[9] = (session.key.dstPort and 0xFF).toByte()
            out.write(req)
            out.flush()

            val connResp = ByteArray(10)
            if (!readFully(inp, connResp) || connResp[1].toInt() != 0x00) {
                throw IllegalStateException("SOCKS5 CONNECT rejected")
            }

            session.socksSocket = sock

            // Reply SYN+ACK to local Android app
            val synAck = buildIpv4TcpPacket(
                srcIp = session.clientDstIpBytes,
                dstIp = session.clientSrcIpBytes,
                srcPort = session.key.dstPort,
                dstPort = session.key.srcPort,
                seq = session.serverIsn,
                ack = session.clientNextSeq,
                flags = 0x12, // SYN + ACK
                payload = ByteArray(0)
            )
            writeToTun(tunOut, synAck)

            // Relay downstream bytes back into TUN
            val downBuf = ByteArray(1340)
            while (running.get() && !session.closed && !sock.isClosed) {
                val read = inp.read(downBuf)
                if (read == -1) break
                val chunk = downBuf.copyOfRange(0, read)
                val dataPkt = buildIpv4TcpPacket(
                    srcIp = session.clientDstIpBytes,
                    dstIp = session.clientSrcIpBytes,
                    srcPort = session.key.dstPort,
                    dstPort = session.key.srcPort,
                    seq = session.serverSeq,
                    ack = session.clientNextSeq,
                    flags = 0x18, // PSH + ACK
                    payload = chunk
                )
                session.serverSeq = (session.serverSeq + read.toLong()) and 0xFFFFFFFFL
                writeToTun(tunOut, dataPkt)
                recordVpnBytes(read.toLong())
            }

            if (!session.closed) {
                val finPkt = buildIpv4TcpPacket(
                    srcIp = session.clientDstIpBytes,
                    dstIp = session.clientSrcIpBytes,
                    srcPort = session.key.dstPort,
                    dstPort = session.key.srcPort,
                    seq = session.serverSeq,
                    ack = session.clientNextSeq,
                    flags = 0x11,
                    payload = ByteArray(0)
                )
                session.serverSeq = (session.serverSeq + 1L) and 0xFFFFFFFFL
                writeToTun(tunOut, finPkt)
            }
        } catch (_: Throwable) {
            if (!session.closed) {
                sendRstToTun(session, tunOut)
            }
        } finally {
            closeTcpSession(session)
            runCatching { sock?.close() }
        }
    }

    private fun sendRstToTun(session: TcpSession, tunOut: FileOutputStream) {
        val rst = buildIpv4TcpPacket(
            srcIp = session.clientDstIpBytes,
            dstIp = session.clientSrcIpBytes,
            srcPort = session.key.dstPort,
            dstPort = session.key.srcPort,
            seq = session.serverSeq,
            ack = session.clientNextSeq,
            flags = 0x14, // RST + ACK
            payload = ByteArray(0)
        )
        writeToTun(tunOut, rst)
    }

    private fun closeTcpSession(session: TcpSession) {
        session.closed = true
        tcpSessions.remove(session.key)
        runCatching { session.socksSocket?.close() }
    }

    private fun writeToTun(tunOut: FileOutputStream, bytes: ByteArray) {
        synchronized(writeLock) {
            runCatching {
                tunOut.write(bytes)
            }
        }
    }

    private fun recordVpnBytes(delta: Long) {
        val total = totalBytes.addAndGet(delta)
        BridgeTrafficRegistry.updateFriendState { cur ->
            cur.copy(vpnBytesTransferred = total)
        }
    }

    private fun startVpnForeground(text: String) {
        val openAppIntent = PendingIntent.getActivity(
            this,
            520,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            521,
            Intent(this, BridgeVpnService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification: Notification = NotificationCompat.Builder(this, KartiApplication.CHANNEL_BRIDGE)
            .setSmallIcon(R.mipmap.ic_launcher_round)
            .setContentTitle("جسر كرتي لكل التطبيقات 🚀")
            .setContentText(text)
            .setContentIntent(openAppIntent)
            .addAction(0, "فصل الجسر", stopIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, VPN_NOTIFICATION_ID, notification, fgsType)
    }

    private fun stopVpnSession(stopServiceAfter: Boolean = true) {
        running.set(false)
        for (sess in tcpSessions.values) {
            sess.closed = true
            runCatching { sess.socksSocket?.close() }
        }
        tcpSessions.clear()
        runCatching { tunReadThread?.interrupt() }
        tunReadThread = null
        runCatching { tunInterface?.close() }
        tunInterface = null
        runCatching { workers?.shutdownNow() }
        workers = null

        BridgeTrafficRegistry.updateFriendState {
            it.copy(
                isVpnConnecting = false,
                isVpnConnected = false,
                statusMessage = ""
            )
        }
        if (stopServiceAfter) {
            stopSelf()
        }
    }

    override fun onRevoke() {
        stopVpnSession(stopServiceAfter = true)
        super.onRevoke()
    }

    override fun onDestroy() {
        stopVpnSession(stopServiceAfter = false)
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.example.bridge.ACTION_STOP_VPN"
        const val EXTRA_HOST_IP = "extra_host_ip"
        const val EXTRA_PROXY_PORT = "extra_proxy_port"
        const val EXTRA_SOCKS_PORT = "extra_socks_port"
        const val EXTRA_DNS_PORT = "extra_dns_port"
        const val EXTRA_PASSWORD = "extra_password"
        private const val VPN_NOTIFICATION_ID = 4202

        private fun readFully(inp: java.io.InputStream, dest: ByteArray): Boolean {
            var off = 0
            while (off < dest.size) {
                val r = inp.read(dest, off, dest.size - off)
                if (r < 0) return false
                off += r
            }
            return true
        }

        private fun readU16(buf: ByteArray, off: Int): Int {
            return ((buf[off].toInt() and 0xFF) shl 8) or (buf[off + 1].toInt() and 0xFF)
        }

        private fun readU32(buf: ByteArray, off: Int): Long {
            return ((buf[off].toLong() and 0xFF) shl 24) or
                ((buf[off + 1].toLong() and 0xFF) shl 16) or
                ((buf[off + 2].toLong() and 0xFF) shl 8) or
                (buf[off + 3].toLong() and 0xFF)
        }

        private fun bytesToInt(ip: ByteArray): Int {
            return ((ip[0].toInt() and 0xFF) shl 24) or
                ((ip[1].toInt() and 0xFF) shl 16) or
                ((ip[2].toInt() and 0xFF) shl 8) or
                (ip[3].toInt() and 0xFF)
        }

        private fun writeU16(buf: ByteArray, off: Int, value: Int) {
            buf[off] = ((value ushr 8) and 0xFF).toByte()
            buf[off + 1] = (value and 0xFF).toByte()
        }

        private fun writeU32(buf: ByteArray, off: Int, value: Long) {
            buf[off] = ((value ushr 24) and 0xFF).toByte()
            buf[off + 1] = ((value ushr 16) and 0xFF).toByte()
            buf[off + 2] = ((value ushr 8) and 0xFF).toByte()
            buf[off + 3] = (value and 0xFF).toByte()
        }

        private fun internetChecksum(buf: ByteArray, off: Int, len: Int, initialSum: Long = 0L): Int {
            var sum = initialSum
            var i = off
            val end = off + len
            while (i + 1 < end) {
                val word = ((buf[i].toInt() and 0xFF) shl 8) or (buf[i + 1].toInt() and 0xFF)
                sum += word
                i += 2
            }
            if (i < end) {
                sum += (buf[i].toInt() and 0xFF) shl 8
            }
            while ((sum ushr 16) != 0L) {
                sum = (sum and 0xFFFFL) + (sum ushr 16)
            }
            return (sum.inv() and 0xFFFFL).toInt()
        }

        private fun pseudoHeaderSum(srcIp: ByteArray, dstIp: ByteArray, protocol: Int, segmentLen: Int): Long {
            var sum = 0L
            sum += ((srcIp[0].toInt() and 0xFF) shl 8) or (srcIp[1].toInt() and 0xFF)
            sum += ((srcIp[2].toInt() and 0xFF) shl 8) or (srcIp[3].toInt() and 0xFF)
            sum += ((dstIp[0].toInt() and 0xFF) shl 8) or (dstIp[1].toInt() and 0xFF)
            sum += ((dstIp[2].toInt() and 0xFF) shl 8) or (dstIp[3].toInt() and 0xFF)
            sum += (protocol and 0xFF)
            sum += (segmentLen and 0xFFFF)
            return sum
        }

        fun buildIpv4UdpPacket(
            srcIp: ByteArray,
            dstIp: ByteArray,
            srcPort: Int,
            dstPort: Int,
            payload: ByteArray
        ): ByteArray {
            val udpLen = 8 + payload.size
            val totalLen = 20 + udpLen
            val pkt = ByteArray(totalLen)

            pkt[0] = 0x45
            writeU16(pkt, 2, totalLen)
            pkt[6] = 0x40
            pkt[8] = 64
            pkt[9] = 17 // UDP
            System.arraycopy(srcIp, 0, pkt, 12, 4)
            System.arraycopy(dstIp, 0, pkt, 16, 4)
            writeU16(pkt, 10, internetChecksum(pkt, 0, 20))

            writeU16(pkt, 20, srcPort)
            writeU16(pkt, 22, dstPort)
            writeU16(pkt, 24, udpLen)
            System.arraycopy(payload, 0, pkt, 28, payload.size)
            val pseudo = pseudoHeaderSum(srcIp, dstIp, 17, udpLen)
            writeU16(pkt, 26, internetChecksum(pkt, 20, udpLen, pseudo))
            return pkt
        }

        fun buildIpv4TcpPacket(
            srcIp: ByteArray,
            dstIp: ByteArray,
            srcPort: Int,
            dstPort: Int,
            seq: Long,
            ack: Long,
            flags: Int,
            payload: ByteArray
        ): ByteArray {
            val tcpLen = 20 + payload.size
            val totalLen = 20 + tcpLen
            val pkt = ByteArray(totalLen)

            pkt[0] = 0x45
            writeU16(pkt, 2, totalLen)
            pkt[6] = 0x40
            pkt[8] = 64
            pkt[9] = 6 // TCP
            System.arraycopy(srcIp, 0, pkt, 12, 4)
            System.arraycopy(dstIp, 0, pkt, 16, 4)
            writeU16(pkt, 10, internetChecksum(pkt, 0, 20))

            writeU16(pkt, 20, srcPort)
            writeU16(pkt, 22, dstPort)
            writeU32(pkt, 24, seq)
            writeU32(pkt, 28, ack)
            pkt[32] = 0x50 // 20 bytes TCP header
            pkt[33] = (flags and 0xFF).toByte()
            writeU16(pkt, 34, 65535) // Window size
            if (payload.isNotEmpty()) {
                System.arraycopy(payload, 0, pkt, 40, payload.size)
            }
            val pseudo = pseudoHeaderSum(srcIp, dstIp, 6, tcpLen)
            writeU16(pkt, 36, internetChecksum(pkt, 20, tcpLen, pseudo))
            return pkt
        }
    }
}
