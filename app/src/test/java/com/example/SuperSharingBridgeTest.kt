package com.example

import com.example.bridge.BridgeDiscoveryBeacon
import com.example.bridge.BridgeFormatters
import com.example.bridge.BridgeTrafficRegistry
import com.example.bridge.BridgeVpnService
import com.example.bridge.LocalDnsRelay
import com.example.bridge.MagicPortalWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SuperSharingBridgeTest {

    @Before
    fun setUp() {
        BridgeTrafficRegistry.resetAll()
        BridgeTrafficRegistry.setPasswordProtection(false, "")
        BridgeTrafficRegistry.setDefaultQuotaBytes(0L)
        BridgeTrafficRegistry.setDefaultSpeedLimitBps(0L)
    }

    @After
    fun tearDown() {
        BridgeTrafficRegistry.resetAll()
    }

    @Test
    fun tracksPeerBytesRollingSpeedQuotaAndDisconnect() {
        BridgeTrafficRegistry.setDefaultQuotaBytes(1_000L)
        BridgeTrafficRegistry.ensurePeerRegistered("192.168.43.25", "Samsung-A52")

        assertTrue(BridgeTrafficRegistry.isPeerAllowed("192.168.43.25"))
        BridgeTrafficRegistry.recordBytes("192.168.43.25", downloaded = 600L, uploaded = 100L)
        BridgeTrafficRegistry.tickSpeedsAndPublish()

        val snap1 = BridgeTrafficRegistry.ownerState.value.peers.first()
        assertEquals("Samsung-A52", snap1.deviceName)
        assertEquals(700L, snap1.totalConsumedBytes)
        assertEquals(600L, snap1.currentDownloadSpeedBps)
        assertFalse(snap1.isQuotaExceeded)

        // Exceed 1000 byte quota -> automatically disallowed
        BridgeTrafficRegistry.recordBytes("192.168.43.25", downloaded = 350L)
        BridgeTrafficRegistry.publishSnapshot()
        assertFalse(BridgeTrafficRegistry.isPeerAllowed("192.168.43.25"))
        assertTrue(BridgeTrafficRegistry.ownerState.value.peers.first().isQuotaExceeded)

        // Manual disconnect and re-allow with higher quota
        BridgeTrafficRegistry.setPeerQuota("192.168.43.25", 10_000L)
        BridgeTrafficRegistry.disconnectPeer("192.168.43.25")
        assertFalse(BridgeTrafficRegistry.isPeerAllowed("192.168.43.25"))

        BridgeTrafficRegistry.allowPeerAgain("192.168.43.25")
        assertTrue(BridgeTrafficRegistry.isPeerAllowed("192.168.43.25"))
    }

    @Test
    fun enforcesOptionalPasswordProtectionPerPeerIp() {
        BridgeTrafficRegistry.setPasswordProtection(true, "karti99")
        assertTrue(BridgeTrafficRegistry.isPasswordRequired())
        assertFalse(BridgeTrafficRegistry.verifyPassword("wrong", "192.168.43.15"))
        assertFalse(BridgeTrafficRegistry.isIpAuthorized("192.168.43.15"))

        assertTrue(BridgeTrafficRegistry.verifyPassword("karti99", "192.168.43.15"))
        assertTrue(BridgeTrafficRegistry.isIpAuthorized("192.168.43.15"))
    }

    @Test
    fun generatesMagicPortalHtmlAndWpadPacWithoutExternalAssets() {
        val html = MagicPortalWebServer.buildMagicPortalHtml(
            ownerName = "أحمد",
            hostIp = "192.168.43.1",
            proxyPort = 8080,
            socksPort = 8081,
            portalPort = 8088,
            passwordRequired = false,
            isAlreadyAuthorized = false
        )
        assertTrue(html.contains("مرحباً! صديقك أحمد يشارك معك الإنترنت"))
        assertTrue(html.contains("تشغيل الإنترنت الآن 🚀"))
        assertTrue(html.contains("نسخ إعدادات البروكسي"))
        assertTrue(html.contains("192.168.43.1"))
        assertTrue(html.contains("8080"))

        val pac = MagicPortalWebServer.buildWpadPacScript("192.168.43.1", 8080, 8081)
        assertTrue(pac.contains("FindProxyForURL"))
        assertTrue(pac.contains("PROXY 192.168.43.1:8080; SOCKS5 192.168.43.1:8081; DIRECT"))
    }

    @Test
    fun parsesDiscoveryJsonAndFormatsMetrics() {
        val json = """
            {
              "service": "karti_super_bridge",
              "ownerName": "Galaxy S24",
              "hostIp": "192.168.43.1",
              "proxyPort": 8080,
              "socksPort": 8081,
              "portalPort": 8088,
              "dnsPort": 8053,
              "passwordRequired": true
            }
        """.trimIndent()
        val parsed = BridgeDiscoveryBeacon.parseDiscoveryJson(json)
        assertNotNull(parsed)
        assertEquals("Galaxy S24", parsed?.ownerName)
        assertEquals("192.168.43.1", parsed?.hostIp)
        assertEquals(8080, parsed?.proxyPort)
        assertEquals(8081, parsed?.socksPort)
        assertTrue(parsed?.passwordRequired == true)

        assertEquals("500 ميجا", BridgeFormatters.quotaLabel(500L * 1024L * 1024L))
        assertEquals("2 ميجا/ث", BridgeFormatters.speedLimitLabel(2L * 1024L * 1024L))
    }

    @Test
    fun constructsValidIpv4TunPacketsAndExtractsDnsQueryDomain() {
        val srcIp = byteArrayOf(10, 88, 0, 2)
        val dstIp = byteArrayOf(8, 8, 8, 8)
        val udpPkt = BridgeVpnService.buildIpv4UdpPacket(srcIp, dstIp, 54321, 53, byteArrayOf(1, 2, 3, 4))
        assertEquals(0x45.toByte(), udpPkt[0])
        assertEquals(17.toByte(), udpPkt[9])
        assertEquals(32, udpPkt.size)

        val tcpPkt = BridgeVpnService.buildIpv4TcpPacket(srcIp, dstIp, 50000, 443, 100L, 200L, 0x12, ByteArray(0))
        assertEquals(0x45.toByte(), tcpPkt[0])
        assertEquals(6.toByte(), tcpPkt[9])
        assertEquals(40, tcpPkt.size)

        // Minimal DNS wire query for "example.com"
        val dnsQuery = byteArrayOf(
            0x12, 0x34, 0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            7, 'e'.code.toByte(), 'x'.code.toByte(), 'a'.code.toByte(), 'm'.code.toByte(), 'p'.code.toByte(), 'l'.code.toByte(), 'e'.code.toByte(),
            3, 'c'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
            0, 0x00, 0x01, 0x00, 0x01
        )
        assertEquals("example.com", LocalDnsRelay.extractQueryDomain(dnsQuery))
    }
}
