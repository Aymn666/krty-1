package com.example

import com.example.utils.AccessPointCandidate
import com.example.utils.SignalOptimizerUiState
import com.example.utils.SwitchDiagnosticReport
import com.example.utils.SwitchResult
import com.example.utils.SystemNetworkSnapshot
import com.example.utils.WifiSignalOptimizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class WifiSignalOptimizerVerificationTest {

    private val currentAp = AccessPointCandidate(
        ssid = "FADHA.NET_40",
        bssid = "aa:bb:cc:11:22:01",
        rssiDbm = -78,
        frequencyMhz = 2437
    )

    private val targetAp = AccessPointCandidate(
        ssid = "FADHA.NET_41 5G",
        bssid = "aa:bb:cc:11:22:99",
        rssiDbm = -54,
        frequencyMhz = 5745
    )

    @Before
    fun setUp() {
        WifiSignalOptimizer.resetDiagnosticForTesting()
    }

    @Test
    fun `01 onAvailable fired but currentBssid not targetBssid never returns VERIFIED_CONNECTED`() {
        val eval = WifiSignalOptimizer.evaluateSwitchVerification(
            beforeSsid = currentAp.ssid,
            beforeBssid = currentAp.bssid,
            targetAp = targetAp,
            observedSnapshot = SystemNetworkSnapshot(
                ssid = "FADHA.NET_40",
                bssid = "aa:bb:cc:11:22:01",
                rssiDbm = -77
            ),
            methodUsed = "WIFI_NETWORK_SPECIFIER",
            onAvailableReceived = true,
            bindProcessToNetworkUsed = false,
            timedOutWaitingSystem = true
        )

        assertFalse(eval.verified)
        assertTrue(eval.result != SwitchResult.VERIFIED_CONNECTED)
        assertNull(eval.verifiedAp)
    }

    @Test
    fun `02 UI Switching state keeps currentAp unchanged and does not mark connected prematurely`() {
        val states: List<SignalOptimizerUiState> = listOf(
            SignalOptimizerUiState.Switching(
                currentAp = currentAp,
                targetAp = targetAp
            )
        )
        val uiState = states.first()
        val switchingState = uiState as SignalOptimizerUiState.Switching
        assertEquals(currentAp.bssid, switchingState.currentAp.bssid)
        assertEquals(targetAp.bssid, switchingState.targetAp.bssid)
        assertTrue(switchingState.statusNote.contains("قد يستغرق"))
        assertFalse(uiState is SignalOptimizerUiState.SwitchedSuccess)
    }

    @Test
    fun `03 currentBssid equals targetBssid returns VERIFIED_CONNECTED`() {
        val eval = WifiSignalOptimizer.evaluateSwitchVerification(
            beforeSsid = currentAp.ssid,
            beforeBssid = currentAp.bssid,
            targetAp = targetAp,
            observedSnapshot = SystemNetworkSnapshot(
                ssid = "FADHA.NET_41 5G",
                bssid = "AA:BB:CC:11:22:99",
                rssiDbm = -52,
                frequencyMhz = 5745
            ),
            methodUsed = "WIFI_NETWORK_SUGGESTION",
            onAvailableReceived = false,
            bindProcessToNetworkUsed = false,
            timedOutWaitingSystem = false
        )

        assertEquals(SwitchResult.VERIFIED_CONNECTED, eval.result)
        assertTrue(eval.verified)
        assertEquals("aa:bb:cc:11:22:99", eval.verifiedAp?.bssid)
        assertEquals(-52, eval.verifiedAp?.rssiDbm)
    }

    @Test
    fun `04 old currentBssid remains after timeout returns SYSTEM_KEPT_OLD_BSSID`() {
        val eval = WifiSignalOptimizer.evaluateSwitchVerification(
            beforeSsid = currentAp.ssid,
            beforeBssid = currentAp.bssid,
            targetAp = targetAp,
            observedSnapshot = SystemNetworkSnapshot(
                ssid = currentAp.ssid,
                bssid = currentAp.bssid,
                rssiDbm = -78
            ),
            methodUsed = "WIFI_NETWORK_SUGGESTION",
            onAvailableReceived = false,
            bindProcessToNetworkUsed = false,
            timedOutWaitingSystem = true
        )

        assertEquals(SwitchResult.SYSTEM_KEPT_OLD_BSSID, eval.result)
        assertFalse(eval.verified)
        assertTrue(eval.userMessage.contains("النظام أبقى الهاتف"))
    }

    @Test
    fun `05 bindProcessToNetwork with app specifier active without global switch returns APP_ONLY_NETWORK_AVAILABLE`() {
        val eval = WifiSignalOptimizer.evaluateSwitchVerification(
            beforeSsid = currentAp.ssid,
            beforeBssid = currentAp.bssid,
            targetAp = targetAp,
            observedSnapshot = SystemNetworkSnapshot(
                ssid = currentAp.ssid,
                bssid = currentAp.bssid,
                rssiDbm = -78
            ),
            methodUsed = "WIFI_NETWORK_SPECIFIER",
            onAvailableReceived = true,
            bindProcessToNetworkUsed = true,
            timedOutWaitingSystem = false
        )

        assertEquals(SwitchResult.APP_ONLY_NETWORK_AVAILABLE, eval.result)
        assertFalse(eval.verified)
        assertEquals("تم توفير الشبكة للتطبيق فقط، لكن اتصال الهاتف العام لم يتغير.", eval.userMessage)
    }

    @Test
    fun `06 diagnostic report masks BSSIDs and never exposes full MAC addresses`() {
        val fullBeforeMac = "aa:bb:cc:11:22:01"
        val fullTargetMac = "de:ad:be:ef:44:99"
        val maskedBefore = WifiSignalOptimizer.maskBssid(fullBeforeMac)
        val maskedTarget = WifiSignalOptimizer.maskBssid(fullTargetMac)

        assertEquals("aa:bb:••:••:01", maskedBefore)
        assertEquals("de:ad:••:••:99", maskedTarget)

        val report = SwitchDiagnosticReport(
            beforeSsid = currentAp.ssid,
            beforeBssidMasked = maskedBefore,
            beforeRssiDbm = -78,
            targetSsid = targetAp.ssid,
            targetBssidMasked = maskedTarget,
            targetRssiDbm = -54,
            afterSsid = currentAp.ssid,
            afterBssidMasked = maskedBefore,
            afterRssiDbm = -78,
            methodUsed = "WIFI_NETWORK_SUGGESTION",
            switchResult = SwitchResult.SYSTEM_KEPT_OLD_BSSID,
            reason = "system_kept $fullBeforeMac instead of $fullTargetMac",
            verified = false
        )

        val summary = report.toSafeSummary()
        assertTrue(summary.contains(maskedBefore))
        assertTrue(summary.contains(maskedTarget))
        assertFalse("Full before MAC leaked!", summary.contains(fullBeforeMac, ignoreCase = true))
        assertFalse("Full target MAC leaked!", summary.contains(fullTargetMac, ignoreCase = true))
    }

    @Test
    fun `07 opening system WiFi settings never counts as verified switch success`() {
        WifiSignalOptimizer.recordManualSettingsOpen(currentAp, targetAp)

        val report = WifiSignalOptimizer.lastSwitchDiagnostic.value
        assertEquals("SETTINGS_PANEL", report?.methodUsed)
        assertEquals(SwitchResult.USER_APPROVAL_REQUIRED, report?.switchResult)
        assertEquals(false, report?.verified)
        assertTrue(report?.reason?.contains("opened_system_wifi_settings_panel") == true)
    }
}
