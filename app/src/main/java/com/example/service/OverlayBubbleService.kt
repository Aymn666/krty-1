package com.example.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.Toast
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import com.example.KartiApplication
import com.example.MainActivity
import com.example.R
import com.example.ui.components.SignalOptimizerModal
import com.example.ui.theme.CyanSecondary
import com.example.ui.theme.DeepNavySurface
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.KartiTheme
import com.example.ui.theme.MidnightBg
import com.example.utils.AccessPointCandidate
import com.example.utils.PermissionHelper
import com.example.utils.SignalOptimizerUiState
import com.example.utils.WifiSignalOptimizer
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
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
    private var optimizerOverlayView: ComposeView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var optimizerJob: Job? = null

    private val isQuickMenuVisible = MutableStateFlow(false)
    private val optimizerState = MutableStateFlow<SignalOptimizerUiState>(SignalOptimizerUiState.Hidden)

    override fun onCreate() {
        savedStateRegistryController.performRestore(null)
        super.onCreate()
        startBubbleForeground()
        if (!PermissionHelper.isOverlayGranted(this)) {
            stopSelf()
            return
        }
        CardDispatchCoordinator.setBubbleRunning(true)
        setupBubbleWindow()
        observePortalVisibility()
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
        if (bubbleRoot == null && PermissionHelper.isOverlayGranted(this)) {
            setupBubbleWindow()
        }
        return START_STICKY
    }

    private fun observePortalVisibility() {
        lifecycleScope.launch {
            combine(
                CardDispatchCoordinator.isPortalBrowserOpen,
                CardDispatchCoordinator.isScannerOverlayRunning,
                isQuickMenuVisible,
                optimizerState
            ) { isPortalOpen, isScannerOpen, quickMenuOpen, optState ->
                isPortalOpen || isScannerOpen || quickMenuOpen || optState !is SignalOptimizerUiState.Hidden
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
        isQuickMenuVisible.value = true

        val view = ComposeView(this).apply {
            setViewTreeLifecycleOwner(this@OverlayBubbleService)
            setViewTreeViewModelStoreOwner(this@OverlayBubbleService)
            setViewTreeSavedStateRegistryOwner(this@OverlayBubbleService)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                KartiTheme {
                    val networkName by CardDispatchCoordinator.detectedNetworkName.collectAsStateWithLifecycle()
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                        BubbleQuickMenuContent(
                            networkName = networkName,
                            onScanCard = { launchScannerFromBubble() },
                            onOptimizeSignal = { startSignalOptimizationFromBubble() },
                            onHideBubble = { stopBubbleImmediately() },
                            onDismiss = { dismissQuickMenuOverlay() }
                        )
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
        }

        quickMenuOverlayView = view
        runCatching { wm.addView(view, overlayParams) }
    }

    private fun dismissQuickMenuOverlay() {
        isQuickMenuVisible.value = false
        quickMenuOverlayView?.let { view ->
            runCatching { windowManager?.removeViewImmediate(view) }
        }
        quickMenuOverlayView = null
    }

    private fun startSignalOptimizationFromBubble() {
        dismissQuickMenuOverlay()

        if (!PermissionHelper.isLocationGranted(this)) {
            // Runtime permission dialogs must be requested from an Activity
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
                putExtra(MainActivity.EXTRA_RUN_SIGNAL_OPTIMIZER, true)
            }
            runCatching { startActivity(intent) }
            return
        }

        ensureOptimizerOverlayAttached()
        runSignalScan()
    }

    private fun ensureOptimizerOverlayAttached() {
        if (optimizerOverlayView != null) return
        val wm = windowManager ?: return

        val view = ComposeView(this).apply {
            setViewTreeLifecycleOwner(this@OverlayBubbleService)
            setViewTreeViewModelStoreOwner(this@OverlayBubbleService)
            setViewTreeSavedStateRegistryOwner(this@OverlayBubbleService)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                KartiTheme {
                    val state by optimizerState.collectAsStateWithLifecycle()
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                        SignalOptimizerModal(
                            state = state,
                            onSwitchToBestAp = { cur, best ->
                                switchToStrongerApFromBubble(cur, best)
                            },
                            onRescan = { runSignalScan() },
                            onRequestLocationPermission = {
                                dismissOptimizerOverlay()
                                startSignalOptimizationFromBubble()
                            },
                            onOpenLocationSettings = {
                                dismissOptimizerOverlay()
                                PermissionHelper.openLocationSettings(this@OverlayBubbleService)
                            },
                            onDismiss = { dismissOptimizerOverlay() }
                        )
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
        }

        optimizerOverlayView = view
        runCatching { wm.addView(view, overlayParams) }
    }

    private fun runSignalScan() {
        optimizerJob?.cancel()
        val net = CardDispatchCoordinator.detectedNetworkName.value
        optimizerState.value = SignalOptimizerUiState.Scanning(net)
        optimizerJob = lifecycleScope.launch {
            val result = WifiSignalOptimizer.scanAndEvaluate(this@OverlayBubbleService)
            optimizerState.value = result
            when (result) {
                is SignalOptimizerUiState.LocationOff -> {
                    Toast.makeText(
                        this@OverlayBubbleService,
                        result.message,
                        Toast.LENGTH_LONG
                    ).show()
                }
                is SignalOptimizerUiState.AlreadyOptimal -> {
                    Toast.makeText(
                        this@OverlayBubbleService,
                        "أنت متصل حالياً بأفضل إشارة متاحة (${result.currentAp.signalPercent}%)",
                        Toast.LENGTH_LONG
                    ).show()
                }
                else -> Unit
            }
        }
    }

    private fun switchToStrongerApFromBubble(
        currentAp: AccessPointCandidate,
        bestAp: AccessPointCandidate
    ) {
        optimizerJob?.cancel()
        optimizerState.value = SignalOptimizerUiState.Switching(currentAp, bestAp)
        optimizerJob = lifecycleScope.launch {
            val result = WifiSignalOptimizer.switchToStrongerAp(
                context = this@OverlayBubbleService,
                currentAp = currentAp,
                targetAp = bestAp
            )
            optimizerState.value = result
            if (result is SignalOptimizerUiState.SwitchedSuccess) {
                val app = applicationContext as? KartiApplication
                val vibrate = app?.settingsDataStore?.settingsFlow?.first()?.vibrationEnabled ?: true
                if (vibrate) {
                    PermissionHelper.triggerSuccessVibration(this@OverlayBubbleService)
                }
                Toast.makeText(
                    this@OverlayBubbleService,
                    result.message,
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun dismissOptimizerOverlay() {
        optimizerJob?.cancel()
        optimizerState.value = SignalOptimizerUiState.Hidden
        optimizerOverlayView?.let { view ->
            runCatching { windowManager?.removeViewImmediate(view) }
        }
        optimizerOverlayView = null
    }

    private fun stopBubbleImmediately() {
        dismissQuickMenuOverlay()
        dismissOptimizerOverlay()
        bubbleRoot?.let { view ->
            view.visibility = View.GONE
            runCatching { windowManager?.removeViewImmediate(view) }
        }
        bubbleRoot = null
        stopSelf()
    }

    override fun onDestroy() {
        optimizerJob?.cancel()
        dismissQuickMenuOverlay()
        dismissOptimizerOverlay()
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
    onScanCard: () -> Unit,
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
