package com.example

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.example.service.CardDispatchCoordinator
import com.example.ui.components.SignalOptimizerModal
import com.example.ui.theme.KartiTheme
import com.example.utils.AccessPointCandidate
import com.example.utils.PermissionHelper
import com.example.utils.SignalOptimizerUiState
import com.example.utils.WifiSignalOptimizer
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Standalone translucent Activity hosting the Smart AP Roaming & Signal Optimizer UI
 * when opened from the Floating Bubble quick menu. Completely decoupled from
 * OverlayBubbleService and HotspotNotificationListener so Wi-Fi scanning never
 * delays floating bubble appearance.
 */
class SignalOptimizerActivity : ComponentActivity() {

    private var scanJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            val scope = rememberCoroutineScope()
            var optimizerState by remember {
                mutableStateOf<SignalOptimizerUiState>(
                    SignalOptimizerUiState.Scanning(CardDispatchCoordinator.detectedNetworkName.value)
                )
            }

            fun triggerScan() {
                scanJob?.cancel()
                val net = CardDispatchCoordinator.detectedNetworkName.value
                optimizerState = SignalOptimizerUiState.Scanning(net)
                scanJob = scope.launch {
                    val result = WifiSignalOptimizer.scanAndEvaluate(this@SignalOptimizerActivity)
                    optimizerState = result
                    when (result) {
                        is SignalOptimizerUiState.LocationOff -> {
                            Toast.makeText(
                                this@SignalOptimizerActivity,
                                result.message,
                                Toast.LENGTH_LONG
                            ).show()
                        }
                        is SignalOptimizerUiState.AlreadyOptimal -> {
                            Toast.makeText(
                                this@SignalOptimizerActivity,
                                "لا يوجد برج أقوى متاح حالياً (${result.currentAp.signalPercent}%)",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                        else -> Unit
                    }
                }
            }

            fun switchToBest(currentAp: AccessPointCandidate, bestAp: AccessPointCandidate) {
                scanJob?.cancel()
                optimizerState = SignalOptimizerUiState.Switching(currentAp, bestAp)
                scanJob = scope.launch {
                    val result = WifiSignalOptimizer.switchToStrongerAp(
                        context = this@SignalOptimizerActivity,
                        currentAp = currentAp,
                        targetAp = bestAp
                    )
                    optimizerState = result
                    when (result) {
                        is SignalOptimizerUiState.SwitchedSuccess -> {
                            val app = applicationContext as? KartiApplication
                            val vibrate = app?.settingsDataStore?.settingsFlow?.first()?.vibrationEnabled ?: true
                            if (vibrate) {
                                PermissionHelper.triggerSuccessVibration(this@SignalOptimizerActivity)
                            }
                            Toast.makeText(
                                this@SignalOptimizerActivity,
                                result.message,
                                Toast.LENGTH_LONG
                            ).show()
                        }
                        is SignalOptimizerUiState.SystemApprovalRequired -> {
                            Toast.makeText(
                                this@SignalOptimizerActivity,
                                result.message,
                                Toast.LENGTH_LONG
                            ).show()
                        }
                        else -> Unit
                    }
                }
            }

            fun forceReconnect() {
                scanJob?.cancel()
                val net = CardDispatchCoordinator.detectedNetworkName.value
                optimizerState = SignalOptimizerUiState.Scanning(net)
                scanJob = scope.launch {
                    val result = WifiSignalOptimizer.forceReconnectStrongest(this@SignalOptimizerActivity)
                    optimizerState = result
                    if (result is SignalOptimizerUiState.SwitchedSuccess) {
                        val app = applicationContext as? KartiApplication
                        val vibrate = app?.settingsDataStore?.settingsFlow?.first()?.vibrationEnabled ?: true
                        if (vibrate) {
                            PermissionHelper.triggerSuccessVibration(this@SignalOptimizerActivity)
                        }
                        Toast.makeText(
                            this@SignalOptimizerActivity,
                            result.message,
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }

            val permissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestMultiplePermissions()
            ) {
                if (PermissionHelper.isLocationGranted(this@SignalOptimizerActivity)) {
                    triggerScan()
                } else {
                    optimizerState = SignalOptimizerUiState.PermissionRequired(
                        "يتطلب نظام أندرويد صلاحية الموقع والأجهزة القريبة لفحص جميع أبراج الواي فاي المحيطة."
                    )
                }
            }

            LaunchedEffect(Unit) {
                if (PermissionHelper.isLocationGranted(this@SignalOptimizerActivity)) {
                    triggerScan()
                } else {
                    permissionLauncher.launch(PermissionHelper.requiredWifiScanPermissions())
                }
            }

            KartiTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        SignalOptimizerModal(
                            state = optimizerState,
                            onSwitchToBestAp = { cur, best -> switchToBest(cur, best) },
                            onForceReconnectStrongest = { forceReconnect() },
                            onRescan = {
                                if (PermissionHelper.isLocationGranted(this@SignalOptimizerActivity)) {
                                    triggerScan()
                                } else {
                                    permissionLauncher.launch(PermissionHelper.requiredWifiScanPermissions())
                                }
                            },
                            onRequestLocationPermission = {
                                permissionLauncher.launch(PermissionHelper.requiredWifiScanPermissions())
                            },
                            onOpenLocationSettings = {
                                PermissionHelper.openLocationSettings(this@SignalOptimizerActivity)
                            },
                            onOpenWifiSettings = {
                                val (cur, tgt) = when (val s = optimizerState) {
                                    is SignalOptimizerUiState.FoundBetterAp -> s.currentAp to s.bestAp
                                    is SignalOptimizerUiState.SwitchOutcomeState -> s.currentAp to s.targetAp
                                    is SignalOptimizerUiState.SystemApprovalRequired -> null to s.targetAp
                                    is SignalOptimizerUiState.AlreadyOptimal -> s.currentAp to null
                                    else -> null to null
                                }
                                if (!WifiSignalOptimizer.openSystemWifiChooser(this@SignalOptimizerActivity, cur, tgt)) {
                                    CardDispatchCoordinator.openWifiSettings(this@SignalOptimizerActivity)
                                }
                            },
                            onDismiss = {
                                scanJob?.cancel()
                                finish()
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        scanJob?.cancel()
        super.onDestroy()
    }
}
