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

        assertTrue(WifiSignalOptimizer.isOpenCapabilities("[ESS]"))
        assertFalse(WifiSignalOptimizer.isOpenCapabilities("[WPA2-PSK-CCMP][ESS]"))
    }

    @Test
    fun suggestsStrongerSameSsidBssidWhileIgnoringOtherNetworks() {
        val current = AccessPointCandidate(
            ssid = "AlQamar",
            bssid = "aa:bb:cc:11:22:01",
            rssiDbm = -82 // 36%
        )
        val scanned = listOf(
            // Same AP as current
            AccessPointCandidate(ssid = "AlQamar", bssid = "AA:BB:CC:11:22:01", rssiDbm = -82),
            // Different SSID with even stronger signal — MUST be ignored
            AccessPointCandidate(ssid = "OtherHotspot", bssid = "ff:ee:dd:99:88:77", rssiDbm = -45),
            // Slightly stronger same-SSID AP
            AccessPointCandidate(ssid = "AlQamar", bssid = "aa:bb:cc:11:22:02", rssiDbm = -70),
            // Best same-SSID AP (90%)
            AccessPointCandidate(ssid = "AlQamar", bssid = "aa:bb:cc:11:22:03", rssiDbm = -55)
        )

        val decision = WifiSignalOptimizer.evaluateRoamingDecision(current, scanned)
        assertTrue(decision is SignalOptimizerUiState.FoundBetterAp)
        val found = decision as SignalOptimizerUiState.FoundBetterAp
        assertEquals("aa:bb:cc:11:22:03", found.bestAp.bssid)
        assertEquals(90, found.bestAp.signalPercent)
        assertEquals(36, found.currentAp.signalPercent)
        assertEquals(3, found.sameSsidCount)
    }

    @Test
    fun returnsAlreadyOptimalWhenCurrentBssidIsStrongestOrWithinSmallMargin() {
        val current = AccessPointCandidate(
            ssid = "ZainNet",
            bssid = "11:22:33:44:55:01",
            rssiDbm = -58 // 84%
        )
        val scanned = listOf(
            AccessPointCandidate(ssid = "ZainNet", bssid = "11:22:33:44:55:01", rssiDbm = -58),
            // Only +3 dBm better (not a clear advantage)
            AccessPointCandidate(ssid = "ZainNet", bssid = "11:22:33:44:55:02", rssiDbm = -55),
            // Weaker backup AP
            AccessPointCandidate(ssid = "ZainNet", bssid = "11:22:33:44:55:03", rssiDbm = -76)
        )

        val decision = WifiSignalOptimizer.evaluateRoamingDecision(current, scanned)
        assertTrue(decision is SignalOptimizerUiState.AlreadyOptimal)
        val optimal = decision as SignalOptimizerUiState.AlreadyOptimal
        assertEquals(84, optimal.currentAp.signalPercent)
        assertEquals(3, optimal.sameSsidCount)
    }
}
