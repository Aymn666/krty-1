package com.example.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ConfirmationNumber
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.example.BuildConfig
import com.example.KartiApplication
import com.example.MainActivity
import com.example.R
import com.example.SignalOptimizerActivity
import com.example.data.local.LastCardByProviderStore
import com.example.data.local.LastProviderCard
import com.example.ui.components.CardBeamQrModal
import com.example.ui.components.ScannedCodeReviewPanel
import com.example.ui.theme.CyanSecondary
import com.example.ui.theme.DeepNavySurface
import com.example.ui.theme.ElevatedNavyCard
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.KartiTheme
import com.example.ui.theme.MidnightBg
import com.example.utils.PermissionHelper
import com.example.utils.QrBeamCodec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.math.abs

class OverlayBubbleService :
    LifecycleService(),
    SavedStateRegistryOwner,
    ViewModelStoreOwner {

    private val savedStateRegistryController = SavedStateRegistryController.create(this)
    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateRegistryController.savedStateRegistry

    private val store = ViewModelStore()
    override val viewModelStore: ViewModelStore
        get() = store

    private var windowManager: WindowManager? = null
    private var bubbleRoot: FrameLayout? = null
    private var quickMenuOverlayView: ComposeView? = null
    private var quickMenuOverlayParams: WindowManager.LayoutParams? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private val isQuickMenuVisible = MutableStateFlow(false)
    private val quickMenuOpenVersion = MutableStateFlow(0L)
    private val liveWifiSsid = MutableStateFlow("")
    private val isWifiConnected = MutableStateFlow(false)
    private var wifiConnectivityCallback: ConnectivityManager.NetworkCallback? = null
    private var wifiBroadcastReceiver: BroadcastReceiver? = null

    override fun onCreate() {
        savedStateRegistryController.performRestore(null)
        super.onCreate()
        LastCardByProviderStore.ensureListenerRegistered(applicationContext)
        startBubbleForeground()
        if (!PermissionHelper.isOverlayGranted(this)) {
            stopSelf()
            return
        }
        CardDispatchCoordinator.setBubbleRunning(true)
        setupBubbleWindow()
        observePortalVisibility()
        registerLiveWifiObserver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            stopBubbleImmediately()
            return START_NOT_STICKY
        }
        val networkName = intent?.getStringExtra(EXTRA_NETWORK_NAME).orEmpty()
        if (networkName.isNotBlank()) {
            CardDispatchCoordinator.updateDetectedNetwork(this, networkName)
        }
        refreshLiveWifiState()
        if (bubbleRoot == null && PermissionHelper.isOverlayGranted(this)) {
            setupBubbleWindow()
        }
        return START_STICKY
    }

    private fun registerLiveWifiObserver() {
        refreshLiveWifiState()

        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm != null && wifiConnectivityCallback == null) {
            val callback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
                    override fun onAvailable(network: Network) {
                        refreshLiveWifiState()
                    }

                    override fun onCapabilitiesChanged(
                        network: Network,
                        networkCapabilities: NetworkCapabilities
                    ) {
                        val directSsid = LastCardByProviderStore.cleanRawSsid(
                            (networkCapabilities.transportInfo as? WifiInfo)?.ssid
                        )
                        refreshLiveWifiState(directSsid)
                    }

                    override fun onLost(network: Network) {
                        refreshLiveWifiState()
                    }
                }
            } else {
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        refreshLiveWifiState()
                    }

                    override fun onCapabilitiesChanged(
                        network: Network,
                        networkCapabilities: NetworkCapabilities
                    ) {
                        val directSsid = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            LastCardByProviderStore.cleanRawSsid(
                                (networkCapabilities.transportInfo as? WifiInfo)?.ssid
                            )
                        } else {
                            ""
                        }
                        refreshLiveWifiState(directSsid)
                    }

                    override fun onLost(network: Network) {
                        refreshLiveWifiState()
                    }
                }
            }
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            runCatching {
                cm.registerNetworkCallback(request, callback)
                wifiConnectivityCallback = callback
            }
        }

        if (wifiBroadcastReceiver == null) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    refreshLiveWifiState()
                }
            }
            val filter = IntentFilter().apply {
                @Suppress("DEPRECATION")
                addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION)
                addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
            }
            runCatching {
                ContextCompat.registerReceiver(
                    this,
                    receiver,
                    filter,
                    ContextCompat.RECEIVER_EXPORTED
                )
                wifiBroadcastReceiver = receiver
            }
        }
    }

    private fun unregisterLiveWifiObserver() {
        wifiConnectivityCallback?.let { cb ->
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            runCatching { cm?.unregisterNetworkCallback(cb) }
        }
        wifiConnectivityCallback = null
        wifiBroadcastReceiver?.let { receiver ->
            runCatching { unregisterReceiver(receiver) }
        }
        wifiBroadcastReceiver = null
    }

    private fun refreshLiveWifiState(hintSsid: String = "") {
        val connected = LastCardByProviderStore.hasActiveWifiTransport(this)
        isWifiConnected.value = connected
        if (!connected) {
            liveWifiSsid.value = ""
            return
        }
        val resolved = LastCardByProviderStore.cleanRawSsid(hintSsid)
            .ifBlank { LastCardByProviderStore.resolveCurrentWifiSsid(this) }
        if (resolved.isNotBlank()) {
            liveWifiSsid.value = resolved
            if (resolved != CardDispatchCoordinator.detectedNetworkName.value) {
                CardDispatchCoordinator.updateDetectedNetwork(this, resolved)
            }
        } else {
            liveWifiSsid.value = ""
        }
    }

    private fun observePortalVisibility() {
        lifecycleScope.launch {
            combine(
                CardDispatchCoordinator.isPortalBrowserOpen,
                CardDispatchCoordinator.isScannerOverlayRunning,
                isQuickMenuVisible
            ) { isPortalOpen, isScannerOpen, quickMenuOpen ->
                isPortalOpen || isScannerOpen || quickMenuOpen
            }.collectLatest { shouldHide ->
                bubbleRoot?.visibility = if (shouldHide) View.GONE else View.VISIBLE
            }
        }
    }

    private fun startBubbleForeground() {
        val openAppIntent = PendingIntent.getActivity(
            this,
            100,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            101,
            Intent(this, OverlayBubbleService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification: Notification = NotificationCompat.Builder(this, KartiApplication.CHANNEL_BUBBLE)
            .setSmallIcon(R.mipmap.ic_launcher_round)
            .setContentTitle(getString(R.string.bubble_notif_title))
            .setContentText(getString(R.string.bubble_notif_text))
            .setContentIntent(openAppIntent)
            .addAction(0, "إخفاء الأيقونة", stopIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupBubbleWindow() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val density = resources.displayMetrics.density
        val bubbleSizePx = (60 * density).toInt()
        val closeSizePx = (26 * density).toInt()
        val wrapperSizePx = (72 * density).toInt()
        val screenWidth = resources.displayMetrics.widthPixels

        val root = FrameLayout(this)

        val circleBg = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.parseColor("#00E676"), Color.parseColor("#00B0FF"))
        ).apply {
            shape = GradientDrawable.OVAL
            setStroke((2.5f * density).toInt(), Color.parseColor("#07111E"))
        }

        val innerCircle = FrameLayout(this).apply {
            background = circleBg
            elevation = 10f * density
        }

        val cameraIcon = ImageView(this).apply {
            setImageResource(android.R.drawable.ic_menu_camera)
            setColorFilter(Color.parseColor("#07111E"))
            val pad = (14 * density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        innerCircle.addView(
            cameraIcon,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        val bubbleParams = FrameLayout.LayoutParams(bubbleSizePx, bubbleSizePx).apply {
            gravity = Gravity.BOTTOM or Gravity.START
        }
        root.addView(innerCircle, bubbleParams)

        // Dismiss badge on top-end corner
        val closeBadge = ImageView(this).apply {
            setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
            setColorFilter(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#D32F2F"))
                setStroke((1.5f * density).toInt(), Color.parseColor("#07111E"))
            }
            val p = (4 * density).toInt()
            setPadding(p, p, p, p)
            isClickable = true
            isFocusable = true
            setOnClickListener { stopBubbleImmediately() }
        }
        val closeParams = FrameLayout.LayoutParams(closeSizePx, closeSizePx).apply {
            gravity = Gravity.TOP or Gravity.END
        }
        root.addView(closeBadge, closeParams)

        val params = WindowManager.LayoutParams(
            wrapperSizePx,
            wrapperSizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = screenWidth - wrapperSizePx - (12 * density).toInt()
            y = (resources.displayMetrics.heightPixels * 0.42f).toInt()
        }

        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var isDragging = false

        innerCircle.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                        isDragging = true
                    }
                    if (isDragging) {
                        params.x = (initialX + dx).coerceIn(0, screenWidth - wrapperSizePx)
                        params.y = (initialY + dy).coerceIn(
                            (24 * density).toInt(),
                            resources.displayMetrics.heightPixels - wrapperSizePx - (48 * density).toInt()
                        )
                        runCatching { windowManager?.updateViewLayout(root, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!isDragging) {
                        onBubbleTapped()
                    } else {
                        val center = params.x + wrapperSizePx / 2
                        params.x = if (center < screenWidth / 2) {
                            (8 * density).toInt()
                        } else {
                            screenWidth - wrapperSizePx - (8 * density).toInt()
                        }
                        runCatching { windowManager?.updateViewLayout(root, params) }
                    }
                    true
                }
                else -> false
            }
        }

        bubbleRoot = root
        layoutParams = params
        root.visibility = if (
            CardDispatchCoordinator.isPortalBrowserOpen.value ||
            CardDispatchCoordinator.isScannerOverlayRunning.value
        ) {
            View.GONE
        } else {
            View.VISIBLE
        }
        runCatching { windowManager?.addView(root, params) }
    }

    private fun onBubbleTapped() {
        refreshLiveWifiState()
        if (!PermissionHelper.isOverlayGranted(this)) {
            CardDispatchCoordinator.openInAppPortal(
                context = this,
                autoStartScanner = true
            )
            return
        }
        showQuickMenuOverlay()
    }

    private fun launchScannerFromBubble() {
        dismissQuickMenuOverlay()
        if (PermissionHelper.isCameraGranted(this) && PermissionHelper.isOverlayGranted(this)) {
            val scannerIntent = Intent(this, ScannerOverlayService::class.java)
            runCatching {
                ContextCompat.startForegroundService(this, scannerIntent)
            }.onFailure {
                CardDispatchCoordinator.openInAppPortal(
                    context = this,
                    autoStartScanner = true
                )
            }
        } else {
            CardDispatchCoordinator.openInAppPortal(
                context = this,
                autoStartScanner = true
            )
        }
    }

    private fun showQuickMenuOverlay() {
        if (quickMenuOverlayView != null) return
        val wm = windowManager ?: return
        refreshLiveWifiState()
        quickMenuOpenVersion.value = quickMenuOpenVersion.value + 1L
        isQuickMenuVisible.value = true

        val selectedCardState = mutableStateOf<LastProviderCard?>(null)
        val beamCodeState = mutableStateOf<String?>(null)

        val view = ComposeView(this).apply {
            setViewTreeLifecycleOwner(this@OverlayBubbleService)
            setViewTreeViewModelStoreOwner(this@OverlayBubbleService)
            setViewTreeSavedStateRegistryOwner(this@OverlayBubbleService)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            isFocusableInTouchMode = true
            setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    when {
                        beamCodeState.value != null -> beamCodeState.value = null
                        selectedCardState.value != null -> selectedCardState.value = null
                        else -> dismissQuickMenuOverlay()
                    }
                    true
                } else {
                    false
                }
            }
            setContent {
                KartiTheme {
                    val liveSsid by liveWifiSsid.collectAsStateWithLifecycle()
                    val detectedFallback by CardDispatchCoordinator.detectedNetworkName.collectAsStateWithLifecycle()
                    val storeVersion by LastCardByProviderStore.updatesFlow.collectAsStateWithLifecycle()
                    val openVersion by quickMenuOpenVersion.collectAsStateWithLifecycle()

                    val displayedSsid = liveSsid.ifBlank { detectedFallback }
                    val providerKey = remember(displayedSsid) {
                        LastCardByProviderStore.getProviderKey(displayedSsid)
                    }
                    var matchedProviderCard by remember(displayedSsid, providerKey, storeVersion, openVersion) {
                        mutableStateOf(
                            LastCardByProviderStore.getLastCard(applicationContext, displayedSsid)
                                ?: LastCardByProviderStore.getLastCardByProvider(applicationContext, providerKey)
                        )
                    }

                    LaunchedEffect(displayedSsid, providerKey, storeVersion, openVersion) {
                        val fresh = LastCardByProviderStore.getLastCard(applicationContext, displayedSsid)
                            ?: LastCardByProviderStore.getLastCardByProvider(applicationContext, providerKey)
                        if (fresh != null) {
                            matchedProviderCard = fresh
                            if (BuildConfig.DEBUG) {
                                Log.d(
                                    "LAST_CARD",
                                    "quickMenuRead open=$openVersion ver=$storeVersion ssid='$displayedSsid' key=$providerKey matched=${LastCardByProviderStore.maskCardCode(fresh.code)}"
                                )
                            }
                        } else if (providerKey.isNotBlank()) {
                            val migrated = LastCardByProviderStore.findRoomFallbackAndMigrate(
                                context = applicationContext,
                                ssidOrProvider = displayedSsid.ifBlank { providerKey }
                            )
                            matchedProviderCard = migrated
                            if (BuildConfig.DEBUG) {
                                Log.d(
                                    "LAST_CARD",
                                    "quickMenuRoomFallback open=$openVersion ver=$storeVersion ssid='$displayedSsid' key=$providerKey matched=${migrated?.let { LastCardByProviderStore.maskCardCode(it.code) } ?: "null"}"
                                )
                            }
                        } else {
                            matchedProviderCard = null
                        }
                    }

                    val selectedCard = selectedCardState.value
                    val activeBeamCode = beamCodeState.value

                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                        Box(modifier = Modifier.fillMaxSize()) {
                            if (selectedCard == null) {
                                BubbleQuickMenuContent(
                                    networkName = displayedSsid,
                                    matchedLastCard = matchedProviderCard,
                                    onScanCard = { launchScannerFromBubble() },
                                    onOpenLastCard = { card -> selectedCardState.value = card },
                                    onOptimizeSignal = { startSignalOptimizationFromBubble() },
                                    onHideBubble = { stopBubbleImmediately() },
                                    onDismiss = { dismissQuickMenuOverlay() }
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.68f))
                                        .imePadding()
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null,
                                            onClick = { dismissQuickMenuOverlay() }
                                        )
                                        .padding(horizontal = 16.dp, vertical = 20.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .widthIn(max = 520.dp)
                                            .verticalScroll(rememberScrollState())
                                            .clickable(
                                                interactionSource = remember { MutableInteractionSource() },
                                                indication = null,
                                                onClick = {}
                                            ),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        ScannedCodeReviewPanel(
                                            initialCode = selectedCard.code,
                                            confidence = 1.0f,
                                            alternatives = emptyList(),
                                            sourceLabel = if (providerKey.isNotBlank()) {
                                                "آخر كرت لشبكة $providerKey"
                                            } else {
                                                "آخر كرت لهذه الشبكة"
                                            },
                                            rescanLabel = "رجوع",
                                            networkName = displayedSsid,
                                            onShareBeam = { finalCode ->
                                                beamCodeState.value = finalCode
                                            },
                                            onSilentLogin = { finalCode ->
                                                dismissQuickMenuOverlay()
                                                CardDispatchCoordinator.startSilentLogin(
                                                    context = this@OverlayBubbleService,
                                                    code = finalCode
                                                )
                                            },
                                            onConnectDirect = { finalCode ->
                                                dismissQuickMenuOverlay()
                                                CardDispatchCoordinator.openInAppPortal(
                                                    context = this@OverlayBubbleService,
                                                    autoStartScanner = false,
                                                    prefillCode = finalCode,
                                                    forceAutoClick = true
                                                )
                                            },
                                            onCopyOnly = { finalCode ->
                                                CardDispatchCoordinator.copyToClipboard(
                                                    context = this@OverlayBubbleService,
                                                    code = finalCode,
                                                    showToast = true
                                                )
                                            },
                                            onRescan = {
                                                selectedCardState.value = null
                                            }
                                        )
                                    }
                                }
                            }

                            if (!activeBeamCode.isNullOrBlank()) {
                                CardBeamQrModal(
                                    code = activeBeamCode,
                                    networkName = displayedSsid,
                                    onCopyCode = { copied ->
                                        CardDispatchCoordinator.copyToClipboard(
                                            context = this@OverlayBubbleService,
                                            code = copied,
                                            showToast = true
                                        )
                                    },
                                    onShareText = { codeToShare, netToShare ->
                                        QrBeamCodec.shareCardAsText(
                                            context = this@OverlayBubbleService,
                                            code = codeToShare,
                                            networkName = netToShare
                                        )
                                    },
                                    onOverlayBrightnessChange = { maxBrightness ->
                                        setQuickMenuOverlayMaxBrightness(maxBrightness)
                                    },
                                    onDismiss = {
                                        beamCodeState.value = null
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }

        val overlayParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
            @Suppress("DEPRECATION")
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }

        quickMenuOverlayView = view
        quickMenuOverlayParams = overlayParams
        runCatching {
            wm.addView(view, overlayParams)
            view.requestFocus()
        }
    }

    private fun setQuickMenuOverlayMaxBrightness(enabled: Boolean) {
        val view = quickMenuOverlayView ?: return
        val params = quickMenuOverlayParams ?: return
        params.screenBrightness = if (enabled) {
            WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL
        } else {
            WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
        runCatching { windowManager?.updateViewLayout(view, params) }
    }

    private fun dismissQuickMenuOverlay() {
        isQuickMenuVisible.value = false
        quickMenuOverlayView?.let { view ->
            runCatching { windowManager?.removeViewImmediate(view) }
        }
        quickMenuOverlayView = null
        quickMenuOverlayParams = null
    }

    private fun startSignalOptimizationFromBubble() {
        dismissQuickMenuOverlay()
        val intent = Intent(this, SignalOptimizerActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        runCatching { startActivity(intent) }
    }

    private fun stopBubbleImmediately() {
        PortalNetworkMonitor.markUserDismissedCurrentSession()
        dismissQuickMenuOverlay()
        bubbleRoot?.let { view ->
            view.visibility = View.GONE
            runCatching { windowManager?.removeViewImmediate(view) }
        }
        bubbleRoot = null
        stopSelf()
    }

    override fun onDestroy() {
        unregisterLiveWifiObserver()
        dismissQuickMenuOverlay()
        CardDispatchCoordinator.setBubbleRunning(false)
        bubbleRoot?.let { view ->
            runCatching { windowManager?.removeViewImmediate(view) }
        }
        bubbleRoot = null
        store.clear()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.example.action.STOP_BUBBLE"
        const val EXTRA_NETWORK_NAME = "extra_network_name"
        private const val NOTIFICATION_ID = 4001
    }
}

@Composable
private fun BubbleQuickMenuContent(
    networkName: String,
    matchedLastCard: LastProviderCard?,
    onScanCard: () -> Unit,
    onOpenLastCard: (LastProviderCard) -> Unit,
    onOptimizeSignal: () -> Unit,
    onHideBubble: () -> Unit,
    onDismiss: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.62f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss
            )
            .padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 360.dp)
                .border(1.5.dp, EmeraldPrimary.copy(alpha = 0.55f), RoundedCornerShape(24.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                )
                .testTag("bubble_quick_menu"),
            shape = RoundedCornerShape(24.dp),
            color = DeepNavySurface,
            tonalElevation = 12.dp,
            shadowElevation = 16.dp
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(EmeraldPrimary.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Wifi,
                                contentDescription = null,
                                tint = EmeraldPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Column {
                            Text(
                                text = "القائمة السريعة",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = androidx.compose.ui.graphics.Color.White
                            )
                            if (networkName.isNotBlank()) {
                                Text(
                                    text = networkName,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = CyanSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("bubble_menu_close")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "إغلاق القائمة السريعة",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // 1. Scan Card Now
                Button(
                    onClick = onScanCard,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("bubble_menu_scan_card"),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = EmeraldPrimary,
                        contentColor = MidnightBg
                    )
                ) {
                    Icon(
                        imageVector = Icons.Default.QrCodeScanner,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("مسح كرت الآن 📷", fontWeight = FontWeight.Bold)
                }

                // 2. Last Card for This Network Provider (Smart Provider Grouping)
                val hasLastCard = matchedLastCard != null && matchedLastCard.code.isNotBlank()
                val lastCardButtonShape = RoundedCornerShape(14.dp)
                val lastCardBrush = remember {
                    Brush.horizontalGradient(
                        listOf(
                            EmeraldPrimary.copy(alpha = 0.20f),
                            CyanSecondary.copy(alpha = 0.22f)
                        )
                    )
                }
                val lastCardBorderBrush = remember {
                    Brush.horizontalGradient(
                        listOf(
                            EmeraldPrimary.copy(alpha = 0.85f),
                            CyanSecondary.copy(alpha = 0.85f)
                        )
                    )
                }

                Surface(
                    shape = lastCardButtonShape,
                    color = if (hasLastCard) {
                        androidx.compose.ui.graphics.Color.Transparent
                    } else {
                        ElevatedNavyCard
                    },
                    border = if (hasLastCard) {
                        BorderStroke(1.2.dp, lastCardBorderBrush)
                    } else {
                        BorderStroke(1.dp, androidx.compose.ui.graphics.Color.White.copy(alpha = 0.14f))
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 50.dp)
                        .alpha(if (hasLastCard) 1f else 0.4f)
                        .clip(lastCardButtonShape)
                        .then(
                            if (hasLastCard) {
                                Modifier
                                    .background(lastCardBrush)
                                    .clickable {
                                        matchedLastCard?.let(onOpenLastCard)
                                    }
                            } else {
                                Modifier
                            }
                        )
                        .testTag("bubble_menu_last_card")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.ConfirmationNumber,
                            contentDescription = null,
                            tint = if (hasLastCard) EmeraldPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (hasLastCard) {
                                val masked = LastCardByProviderStore.maskCardCode(matchedLastCard!!.code)
                                "آخر كرت لهذه الشبكة: \u2066$masked\u2069 🎫"
                            } else {
                                "لا يوجد كرت سابق لهذه الشبكة"
                            },
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (hasLastCard) FontWeight.Bold else FontWeight.Medium,
                            color = if (hasLastCard) {
                                androidx.compose.ui.graphics.Color.White
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // 3. Optimize Signal
                FilledTonalButton(
                    onClick = onOptimizeSignal,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("bubble_menu_optimize_signal"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.NetworkCheck,
                        contentDescription = null,
                        tint = CyanSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("تحسين الاتصال 📶", fontWeight = FontWeight.Bold)
                }

                // 4. Hide Bubble
                OutlinedButton(
                    onClick = onHideBubble,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("bubble_menu_hide"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.VisibilityOff,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("إخفاء الأيقونة")
                }
            }
        }
    }
}
