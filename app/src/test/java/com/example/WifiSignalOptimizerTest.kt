package com.example

import com.example.utils.AccessPointCandidate
import com.example.utils.SignalOptimizerUiState
import com.example.utils.WifiSignalOptimizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiSignalOptimizerTest {

    @Test
    fun normalizesSsidsBssidsAndSignalMetrics() {
        assertEquals("AlQamar-WiFi", WifiSignalOptimizer.normalizeSsid("\"AlQamar-WiFi\""))
        assertEquals("", WifiSignalOptimizer.normalizeSsid("<unknown ssid>"))
        assertEquals("", WifiSignalOptimizer.normalizeBssid("02:00:00:00:00:00"))
        assertEquals("aa:bb:cc:dd:ee:ff", WifiSignalOptimizer.normalizeBssid(" AA:BB:CC:DD:EE:FF "))

        assertEquals(0, WifiSignalOptimizer.rssiToPercent(-100))
        assertEquals(30, WifiSignalOptimizer.rssiToPercent(-85))
        assertEquals(60, WifiSignalOptimizer.rssiToPercent(-70))
        assertEquals(90, WifiSignalOptimizer.rssiToPercent(-55))
        assertEquals(100, WifiSignalOptimizer.rssiToPercent(-45))

        assertEquals("ضعيفة", WifiSignalOptimizer.percentToQualityLabel(30))
        assertEquals("متوسطة", WifiSignalOptimizer.percentToQualityLabel(50))
        assertEquals("قوية", WifiSignalOptimizer.percentToQualityLabel(65))
        assertEquals("ممتازة", WifiSignalOptimizer.percentToQualityLabel(85))

        assertEquals("5G", WifiSignalOptimizer.resolveBandLabel(5180, "FADHA.NET_40"))
        assertEquals("2.4G", WifiSignalOptimizer.resolveBandLabel(2437, "FADHA.NET_40"))
        assertEquals("5G", WifiSignalOptimizer.resolveBandLabel(0, "#_FADHAA.NET_91 5G"))

        assertTrue(WifiSignalOptimizer.isOpenCapabilities("[ESS]"))
        assertFalse(WifiSignalOptimizer.isOpenCapabilities("[WPA2-PSK-CCMP][ESS]"))
    }

    @Test
    fun filtersSameProviderVariantsAcrossYemenNetworksAndExcludesNeighbors() {
        val currentSsid = "FADHA.NET_40"
        val sameProvider = listOf(
            "FADHA.NET_40",
            "FADHA.NET_40 5G",
            "#_FADHAA.NET_91 5G",
            "#__FADHAA.NET_46 5G",
            "#_FADHAA.NET_93",
            "Fadhaa-st2"
        )
        for (ssid in sameProvider) {
            assertTrue(
                "Expected $ssid to match provider $currentSsid",
                WifiSignalOptimizer.isSameProviderSsid(currentSsid, ssid)
            )
            // Also verify reverse matching direction (#_FADHAA.NET_91 5G -> FADHA.NET_40)
            assertTrue(
                "Expected reverse match $ssid -> $currentSsid",
                WifiSignalOptimizer.isSameProviderSsid(ssid, currentSsid)
            )
        }

        val otherProviders = listOf(
            "AQAMAR-NET-08",
            "AQAMARNET - _-18",
            "AQMARNET- 20",
            "23-ATAQ.NET",
            "SPIDER.NET_2",
            "SPIDER. NET_130_5G",
            "Emperor Net - 58 - 2G - 👑",
            "STEP.NET-1",
            "AL_HADATH.NET_112_5G",
            "888",
            "K",
            "blal-2"
        )
        for (ssid in otherProviders) {
            assertFalse(
                "Expected $ssid NOT to match provider $currentSsid",
                WifiSignalOptimizer.isSameProviderSsid(currentSsid, ssid)
            )
        }
    }

    @Test
    fun evaluatesAllSameProviderApsSortedStrongestFirstWith10DbmAdvantageThreshold() {
        val current = AccessPointCandidate(
            ssid = "FADHA.NET_40",
            bssid = "aa:bb:cc:11:22:01",
            rssiDbm = -78, // 44%
            frequencyMhz = 2437
        )
        val scanned = listOf(
            AccessPointCandidate(ssid = "FADHA.NET_40", bssid = "AA:BB:CC:11:22:01", rssiDbm = -78, frequencyMhz = 2437),
            // Neighboring unrelated provider with strong signal — must be excluded
            AccessPointCandidate(ssid = "SPIDER.NET_103", bssid = "ff:ee:dd:99:88:77", rssiDbm = -45, frequencyMhz = 2412),
            // Same provider towers across 2.4G and 5G
            AccessPointCandidate(ssid = "#_FADHAA.NET_93", bssid = "aa:bb:cc:11:22:04", rssiDbm = -84, frequencyMhz = 2462),
            AccessPointCandidate(ssid = "FADHA.NET_40 5G", bssid = "aa:bb:cc:11:22:02", rssiDbm = -69, frequencyMhz = 5180),
            AccessPointCandidate(ssid = "#_FADHAA.NET_91 5G", bssid = "aa:bb:cc:11:22:03", rssiDbm = -56, frequencyMhz = 5745)
        )

        val decision = WifiSignalOptimizer.evaluateRoamingDecision(current, scanned)
        assertTrue(decision is SignalOptimizerUiState.FoundBetterAp)
        val found = decision as SignalOptimizerUiState.FoundBetterAp
        assertEquals("#_FADHAA.NET_91 5G", found.bestAp.ssid)
        assertEquals("aa:bb:cc:11:22:03", found.bestAp.bssid)
        assertEquals("5G", found.bestAp.bandLabel)
        assertEquals(88, found.bestAp.signalPercent)
        assertEquals(4, found.sameProviderCount)
        assertEquals(listOf("aa:bb:cc:11:22:03", "aa:bb:cc:11:22:02", "aa:bb:cc:11:22:04"), found.otherAps.map { it.bssid })
    }

    @Test
    fun returnsAlreadyOptimalWhileStillPreservingSortedOtherProviderAps() {
        val current = AccessPointCandidate(
            ssid = "FADHA.NET_40 5G",
            bssid = "11:22:33:44:55:01",
            rssiDbm = -60,
            frequencyMhz = 5180
        )
        val scanned = listOf(
            AccessPointCandidate(ssid = "FADHA.NET_40 5G", bssid = "11:22:33:44:55:01", rssiDbm = -60, frequencyMhz = 5180),
            // +5 dBm better (< 10 dBm threshold)
            AccessPointCandidate(ssid = "#_FADHAA.NET_91 5G", bssid = "11:22:33:44:55:02", rssiDbm = -55, frequencyMhz = 5745),
            AccessPointCandidate(ssid = "FADHA.NET_40", bssid = "11:22:33:44:55:03", rssiDbm = -72, frequencyMhz = 2412)
        )

        val decision = WifiSignalOptimizer.evaluateRoamingDecision(current, scanned)
        assertTrue(decision is SignalOptimizerUiState.AlreadyOptimal)
        val optimal = decision as SignalOptimizerUiState.AlreadyOptimal
        assertEquals(3, optimal.sameProviderCount)
        assertEquals(2, optimal.otherAps.size)
        assertEquals("#_FADHAA.NET_91 5G", optimal.otherAps.first().ssid)
    }

    @Test
    fun systemApprovalRequiredContainsExactArabicGuidance() {
        val ap = AccessPointCandidate(
            ssid = "FADHA.NET_40 5G",
            bssid = "11:22:33:44:55:02",
            rssiDbm = -55,
            frequencyMhz = 5180
        )
        val approvalState = SignalOptimizerUiState.SystemApprovalRequired(targetAp = ap)
        assertEquals("يرجى الموافقة على الاتصال بالنقطة الأقوى من حوار النظام", approvalState.message)
    }
}
