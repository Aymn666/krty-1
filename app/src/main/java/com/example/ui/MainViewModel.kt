package com.example.ui

import android.app.Application
import android.content.Intent
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.KartiApplication
import com.example.data.local.CardScanEntity
import com.example.data.local.KartiSettings
import com.example.data.local.LastCardByProviderStore
import com.example.service.AutoFillStatus
import com.example.service.CardDispatchCoordinator
import com.example.service.OverlayBubbleService
import com.example.service.PortalNetworkMonitor
import com.example.service.ScannerOverlayService
import com.example.utils.AccessPointCandidate
import com.example.utils.PermissionHelper
import com.example.utils.PermissionStatus
import com.example.utils.SignalOptimizerUiState
import com.example.utils.WifiSignalOptimizer
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class MainUiState(
    val settings: KartiSettings = KartiSettings(),
    val cardHistory: List<CardScanEntity> = emptyList(),
    val permissions: PermissionStatus = PermissionStatus(),
    val isBubbleRunning: Boolean = false,
    val pendingCode: String? = null,
    val autoFillStatus: AutoFillStatus = AutoFillStatus.Idle,
    val detectedNetwork: String = "",
    val hasAttemptedOverlayGrant: Boolean = false
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as KartiApplication
    private val settingsStore = app.settingsDataStore
    private val historyRepo = app.cardHistoryRepository

    private val _permissions = MutableStateFlow(PermissionHelper.checkAllPermissions(application))
    private val _hasAttemptedOverlayGrant = MutableStateFlow(false)
    private val _signalOptimizerState = MutableStateFlow<SignalOptimizerUiState>(SignalOptimizerUiState.Hidden)
    val signalOptimizerState: StateFlow<SignalOptimizerUiState> = _signalOptimizerState.asStateFlow()
    private var optimizerJob: Job? = null

    val uiState: StateFlow<MainUiState> = combine(
        settingsStore.settingsFlow,
        historyRepo.allCards,
        _permissions,
        CardDispatchCoordinator.isBubbleRunning,
        CardDispatchCoordinator.pendingCardCode,
        CardDispatchCoordinator.autoFillStatus,
        CardDispatchCoordinator.detectedNetworkName,
        _hasAttemptedOverlayGrant
    ) { values ->
        val settings = values[0] as KartiSettings
        @Suppress("UNCHECKED_CAST")
        val history = values[1] as List<CardScanEntity>
        val perms = values[2] as PermissionStatus
        val bubbleRunning = values[3] as Boolean
        val pending = values[4] as String?
        val fillStatus = values[5] as AutoFillStatus
        val network = values[6] as String
        val attemptedOverlay = values[7] as Boolean

        MainUiState(
            settings = settings,
            cardHistory = history,
            permissions = perms,
            isBubbleRunning = bubbleRunning,
            pendingCode = pending,
            autoFillStatus = fillStatus,
            detectedNetwork = network.ifBlank { settings.lastNetworkName },
            hasAttemptedOverlayGrant = attemptedOverlay
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = MainUiState(permissions = PermissionHelper.checkAllPermissions(application))
    )

    fun refreshPermissions() {
        val currentPerms = PermissionHelper.checkAllPermissions(app)
        _permissions.value = currentPerms
        if (currentPerms.overlayGranted) {
            _hasAttemptedOverlayGrant.value = false
        }
        val liveSsid = LastCardByProviderStore.resolveCurrentWifiSsid(app)
        if (liveSsid.isNotBlank()) {
            CardDispatchCoordinator.updateDetectedNetwork(app, liveSsid)
        }
    }

    fun markOverlaySettingsAttempted() {
        _hasAttemptedOverlayGrant.value = true
    }

    fun setAutoFlash(enabled: Boolean) {
        viewModelScope.launch { settingsStore.setAutoFlash(enabled) }
    }

    fun setVibration(enabled: Boolean) {
        viewModelScope.launch { settingsStore.setVibration(enabled) }
    }

    fun setAutoFill(enabled: Boolean) {
        viewModelScope.launch { settingsStore.setAutoFill(enabled) }
    }

    fun setAutoClick(enabled: Boolean) {
        viewModelScope.launch { settingsStore.setAutoClick(enabled) }
    }

    fun setSaveHistory(enabled: Boolean) {
        viewModelScope.launch { settingsStore.setSaveHistory(enabled) }
    }

    fun setFloatingBubbleEnabled(enabled: Boolean) {
        PortalNetworkMonitor.syncBubbleEnabled(app, enabled)
        viewModelScope.launch {
            settingsStore.setFloatingBubble(enabled)
            if (!enabled) {
                stopFloatingBubble()
            }
        }
    }

    fun startFloatingBubble() {
        if (!PermissionHelper.isOverlayGranted(app)) {
            _hasAttemptedOverlayGrant.value = true
            Toast.makeText(app, "فعّل صلاحية الظهور فوق التطبيقات أولاً", Toast.LENGTH_SHORT).show()
            PermissionHelper.openOverlaySettings(app)
            return
        }
        PortalNetworkMonitor.clearUserDismissalLock()
        val intent = Intent(app, OverlayBubbleService::class.java)
        runCatching {
            ContextCompat.startForegroundService(app, intent)
        }.onFailure {
            Toast.makeText(app, "تعذر تشغيل الأيقونة العائمة", Toast.LENGTH_SHORT).show()
        }
    }

    fun stopFloatingBubble() {
        app.stopService(Intent(app, OverlayBubbleService::class.java))
    }

    fun launchScannerOverlay(): Boolean {
        if (!PermissionHelper.isOverlayGranted(app) || !PermissionHelper.isCameraGranted(app)) {
            return false
        }
        val intent = Intent(app, ScannerOverlayService::class.java)
        return runCatching {
            ContextCompat.startForegroundService(app, intent)
            true
        }.getOrDefault(false)
    }

    fun copyCardCode(code: String) {
        CardDispatchCoordinator.copyToClipboard(app, code, showToast = true)
    }

    fun reDispatchCardCode(code: String) {
        CardDispatchCoordinator.openInAppPortal(
            context = app,
            autoStartScanner = false,
            prefillCode = code
        )
    }

    fun openCaptivePortal() {
        CardDispatchCoordinator.openInAppPortal(
            context = app,
            autoStartScanner = false
        )
    }

    fun openCaptivePortalWithScanner() {
        CardDispatchCoordinator.openInAppPortal(
            context = app,
            autoStartScanner = true
        )
    }

    fun clearPendingDispatch() {
        CardDispatchCoordinator.clearPendingCode()
    }

    fun deleteCard(id: Long) {
        viewModelScope.launch { historyRepo.deleteCard(id) }
    }

    fun clearAllHistory() {
        viewModelScope.launch { historyRepo.clearAll() }
    }

    fun startSignalOptimization() {
        optimizerJob?.cancel()
        val currentNet = uiState.value.detectedNetwork
        _signalOptimizerState.value = SignalOptimizerUiState.Scanning(currentNet)
        optimizerJob = viewModelScope.launch {
            val result = WifiSignalOptimizer.scanAndEvaluate(app)
            _signalOptimizerState.value = result
            when (result) {
                is SignalOptimizerUiState.LocationOff -> {
                    Toast.makeText(app, result.message, Toast.LENGTH_LONG).show()
                }
                is SignalOptimizerUiState.AlreadyOptimal -> {
                    Toast.makeText(
                        app,
                        "لا يوجد برج أقوى متاح حالياً (${result.currentAp.signalPercent}%)",
                        Toast.LENGTH_LONG
                    ).show()
                }
                else -> Unit
            }
        }
    }

    fun switchToStrongerAp(currentAp: AccessPointCandidate, bestAp: AccessPointCandidate) {
        optimizerJob?.cancel()
        _signalOptimizerState.value = SignalOptimizerUiState.Switching(currentAp, bestAp)
        optimizerJob = viewModelScope.launch {
            val result = WifiSignalOptimizer.switchToStrongerAp(app, currentAp, bestAp)
            _signalOptimizerState.value = result
            when (result) {
                is SignalOptimizerUiState.SwitchedSuccess -> {
                    if (uiState.value.settings.vibrationEnabled) {
                        PermissionHelper.triggerSuccessVibration(app)
                    }
                    Toast.makeText(app, result.message, Toast.LENGTH_LONG).show()
                }
                is SignalOptimizerUiState.SystemApprovalRequired -> {
                    Toast.makeText(app, result.message, Toast.LENGTH_LONG).show()
                }
                else -> Unit
            }
        }
    }

    fun forceReconnectStrongest() {
        optimizerJob?.cancel()
        val net = uiState.value.detectedNetwork
        _signalOptimizerState.value = SignalOptimizerUiState.Scanning(net)
        optimizerJob = viewModelScope.launch {
            val result = WifiSignalOptimizer.forceReconnectStrongest(app)
            _signalOptimizerState.value = result
            if (result is SignalOptimizerUiState.SwitchedSuccess) {
                if (uiState.value.settings.vibrationEnabled) {
                    PermissionHelper.triggerSuccessVibration(app)
                }
                Toast.makeText(app, result.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    fun dismissSignalOptimizer() {
        optimizerJob?.cancel()
        _signalOptimizerState.value = SignalOptimizerUiState.Hidden
    }
}
