package com.example.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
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
import com.example.ui.components.SilentLoginStatusPill
import com.example.ui.theme.KartiTheme
import com.example.utils.PermissionHelper
import com.example.utils.WifiPortalHelper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Background foreground-service that runs the app's existing Captive Portal WebView
 * discovery and auto-fill engine silently (hidden from view) with a Real DOM & Response
 * Inspector:
 * 1) Captures window.alert dialogs and literal DOM error messages immediately after submit.
 * 2) Monitors the page for 10 seconds if no error appears, then reloads the portal page
 *    in the background and inspects the reloaded DOM + actual internet connectivity before
 *    reporting true success or honest failure.
 */
class SilentPortalLoginService :
    LifecycleService(),
    SavedStateRegistryOwner,
    ViewModelStoreOwner {

    private val savedStateRegistryController = SavedStateRegistryController.create(this)
    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateRegistryController.savedStateRegistry

    private val store = ViewModelStore()
    override val viewModelStore: ViewModelStore
        get() = store

    private val mainHandler = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null
    private var hiddenWebContainer: FrameLayout? = null
    private var statusPillView: ComposeView? = null
    private var webView: WebView? = null

    private var activeCode: String = ""
    private var activeNetworkName: String = ""
    private var usedProbeFallback = false
    private var injectionAttempts = 0
    private var hasSubmittedCode = false
    private var isPageLoading = true
    private var isVerificationReloading = false
    private var reloadFinishedSignal: CompletableDeferred<String>? = null
    private var isTerminalState = false

    private var monitoringJob: Job? = null
    private var timeoutJob: Job? = null
    private var autoFinishJob: Job? = null

    override fun onCreate() {
        savedStateRegistryController.performRestore(null)
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        startSilentForeground("جاري تسجيل الدخول صامتاً...")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val code = intent?.getStringExtra(EXTRA_CARD_CODE)?.trim().orEmpty()
        if (code.isBlank()) {
            stopSelf()
            return START_NOT_STICKY
        }

        val networkExtra = intent?.getStringExtra(EXTRA_NETWORK_NAME).orEmpty()
        activeCode = code
        activeNetworkName = networkExtra.ifBlank { CardDispatchCoordinator.detectedNetworkName.value }

        startLoginAttempt()
        return START_NOT_STICKY
    }

    private fun startLoginAttempt() {
        monitoringJob?.cancel()
        timeoutJob?.cancel()
        autoFinishJob?.cancel()
        reloadFinishedSignal?.cancel()
        reloadFinishedSignal = null
        mainHandler.removeCallbacksAndMessages(null)

        usedProbeFallback = false
        injectionAttempts = 0
        hasSubmittedCode = false
        isPageLoading = true
        isVerificationReloading = false
        isTerminalState = false

        CardDispatchCoordinator.updateSilentLoginState(
            SilentLoginState.Connecting(
                code = activeCode,
                networkName = activeNetworkName,
                phaseText = "⏳ جاري تسجيل الدخول صامتاً..."
            )
        )
        startSilentForeground("⏳ جاري تسجيل الدخول صامتاً بالكود $activeCode...")

        WifiPortalHelper.bindToWifiNetwork(this)
        ensureStatusPillOverlay()
        setupHiddenWebView()

        timeoutJob = lifecycleScope.launch {
            delay(LOGIN_TIMEOUT_MS)
            if (!isTerminalState) {
                CardDispatchCoordinator.copyToClipboard(
                    this@SilentPortalLoginService,
                    activeCode,
                    showToast = false
                )
                handleError(
                    "⚠️ لم يتم تسجيل الدخول، يرجى التحقق من الكرت أو الشبكة"
                )
            }
        }
    }

    private fun startSilentForeground(statusText: String) {
        val openAppIntent = PendingIntent.getActivity(
            this,
            210,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification: Notification = NotificationCompat.Builder(this, KartiApplication.CHANNEL_BUBBLE)
            .setSmallIcon(R.mipmap.ic_launcher_round)
            .setContentTitle(getString(R.string.silent_login_notif_title))
            .setContentText(statusText)
            .setContentIntent(openAppIntent)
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

    private fun ensureStatusPillOverlay() {
        if (!PermissionHelper.isOverlayGranted(this)) return
        if (statusPillView != null) return

        val density = resources.displayMetrics.density
        val pillCompose = ComposeView(this).apply {
            setViewTreeLifecycleOwner(this@SilentPortalLoginService)
            setViewTreeViewModelStoreOwner(this@SilentPortalLoginService)
            setViewTreeSavedStateRegistryOwner(this@SilentPortalLoginService)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                KartiTheme {
                    val state by CardDispatchCoordinator.silentLoginState.collectAsStateWithLifecycle()
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                        Box(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            SilentLoginStatusPill(
                                state = state,
                                onOpenPortal = {
                                    CardDispatchCoordinator.clearSilentLoginState()
                                    CardDispatchCoordinator.openInAppPortal(
                                        context = this@SilentPortalLoginService,
                                        autoStartScanner = false,
                                        prefillCode = activeCode,
                                        forceAutoClick = true
                                    )
                                    stopSelf()
                                },
                                onDismiss = {
                                    CardDispatchCoordinator.clearSilentLoginState()
                                    stopSelf()
                                }
                            )
                        }
                    }
                }
            }
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (42 * density).toInt()
        }

        statusPillView = pillCompose
        runCatching { windowManager?.addView(pillCompose, params) }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupHiddenWebView() {
        destroyHiddenWebViewOnly()

        val startUrl = WifiPortalHelper.resolvePortalStartUrl(this)
        val density = resources.displayMetrics.density
        val viewportWidthPx = (390 * density).toInt().coerceAtLeast(720)
        val viewportHeightPx = (640 * density).toInt().coerceAtLeast(1080)

        val wv = WebView(this).apply {
            val webSettings = this.settings
            webSettings.javaScriptEnabled = true
            webSettings.domStorageEnabled = true
            webSettings.loadsImagesAutomatically = true
            webSettings.useWideViewPort = true
            webSettings.loadWithOverviewMode = true
            webSettings.setSupportMultipleWindows(false)
            webSettings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    isPageLoading = newProgress < 100
                }

                override fun onJsAlert(
                    view: WebView?,
                    url: String?,
                    message: String?,
                    result: JsResult?
                ): Boolean {
                    val alertText = message?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
                    result?.confirm()
                    if (hasSubmittedCode && alertText.isNotBlank() && !isTerminalState) {
                        val lower = alertText.lowercase()
                        val looksPurelyPositive = (
                            lower.contains("تم تسجيل الدخول") ||
                                lower.contains("تم الاتصال") ||
                                lower.contains("logged in") ||
                                lower.contains("success")
                            ) && !containsNegativeHint(lower)
                        if (!looksPurelyPositive) {
                            handleError(alertText)
                        }
                    }
                    return true
                }

                override fun onCreateWindow(
                    view: WebView?,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: Message?
                ): Boolean {
                    val transport = resultMsg?.obj as? WebView.WebViewTransport
                    if (transport != null && view != null) {
                        transport.webView = view
                        resultMsg.sendToTarget()
                        return true
                    }
                    return false
                }
            }

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val scheme = request?.url?.scheme?.lowercase().orEmpty()
                    return scheme != "http" && scheme != "https"
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    isPageLoading = true
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    isPageLoading = false
                    if (isTerminalState) return

                    // Keep window.alert interceptor active on any freshly loaded page
                    view?.evaluateJavascript(WifiPortalHelper.buildPrepareSilentSessionScript(), null)

                    if (isVerificationReloading) {
                        reloadFinishedSignal?.complete(url.orEmpty())
                        return
                    }

                    if (!hasSubmittedCode) {
                        tryInjectSilentCode(view)
                    } else {
                        // Inspect immediately after post-submit redirect/reload for any server-side error
                        inspectForImmediateErrors(view)
                    }
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    super.onReceivedError(view, request, error)
                    if (request?.isForMainFrame == true && !isTerminalState) {
                        if (isVerificationReloading) {
                            reloadFinishedSignal?.complete(view?.url.orEmpty())
                            return
                        }
                        if (!usedProbeFallback) {
                            usedProbeFallback = true
                            WifiPortalHelper.bindToWifiNetwork(this@SilentPortalLoginService)
                            view?.loadUrl(WifiPortalHelper.CAPTIVE_PROBE_URL)
                        } else {
                            CardDispatchCoordinator.copyToClipboard(
                                this@SilentPortalLoginService,
                                activeCode,
                                showToast = false
                            )
                            handleError("تعذر الوصول لبوابة الشبكة — تم نسخ الكود ($activeCode)")
                        }
                    }
                }
            }
        }

        webView = wv

        if (PermissionHelper.isOverlayGranted(this)) {
            val container = FrameLayout(this)
            container.addView(
                wv,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            // Keep alpha = 0f at WindowManager level (invisible on screen) while
            // CSS computed styles inside the WebView retain opacity: 1 and real viewport bounds.
            val hiddenParams = WindowManager.LayoutParams(
                viewportWidthPx,
                viewportHeightPx,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 0
                y = 0
                alpha = 0f
            }
            hiddenWebContainer = container
            runCatching { windowManager?.addView(container, hiddenParams) }
        } else {
            // Without overlay permission, assign explicit offscreen dimensions so DOM elements have rect > 0.
            wv.measure(
                View.MeasureSpec.makeMeasureSpec(viewportWidthPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(viewportHeightPx, View.MeasureSpec.EXACTLY)
            )
            wv.layout(0, 0, viewportWidthPx, viewportHeightPx)
        }

        wv.loadUrl(startUrl)
    }

    private fun tryInjectSilentCode(view: WebView?) {
        if (isTerminalState || hasSubmittedCode) return
        val wv = view ?: return
        if (injectionAttempts >= 3) return

        injectionAttempts++
        // Install alert hook and capture pre-submit DOM lines first, then inject and click login
        wv.evaluateJavascript(WifiPortalHelper.buildPrepareSilentSessionScript()) {
            if (isTerminalState || hasSubmittedCode) return@evaluateJavascript
            val script = WifiPortalHelper.buildAutoFillAndSubmitScript(
                code = activeCode,
                autoClick = true
            )
            wv.evaluateJavascript(script) { raw ->
                if (isTerminalState) return@evaluateJavascript
                val json = parseJsonFromJs(raw) ?: return@evaluateJavascript
                val filled = json.optBoolean("filled", false)
                val submitted = json.optBoolean("submitted", false)

                if (filled && submitted) {
                    hasSubmittedCode = true
                    startTenSecondMonitorAndVerify(wv)
                } else if (filled && !submitted && !isPageLoading && injectionAttempts >= 3) {
                    CardDispatchCoordinator.copyToClipboard(
                        this@SilentPortalLoginService,
                        activeCode,
                        showToast = false
                    )
                    handleError("تم تعبئة الكود لكن تعذر الضغط على زر الدخول تلقائياً")
                } else if (!filled && !isPageLoading && injectionAttempts >= 3) {
                    CardDispatchCoordinator.copyToClipboard(
                        this@SilentPortalLoginService,
                        activeCode,
                        showToast = false
                    )
                    handleError("لم يُعثر على حقل الكرت في البوابة — تم نسخ الكود ($activeCode)")
                }
            }
        }
    }

    /**
     * Step 1 & Step 2 of the Real DOM & Response Inspector:
     * - Monitor DOM & window.alert every 500ms for 10 seconds to catch any immediate error verbatim.
     * - If 10 seconds elapse without an error, trigger a background reload of the portal page
     *   and verify actual logged-in status / internet connectivity on the reloaded page.
     */
    private fun startTenSecondMonitorAndVerify(wv: WebView) {
        monitoringJob?.cancel()
        monitoringJob = lifecycleScope.launch {
            val totalSteps = (MONITOR_WINDOW_MS / MONITOR_POLL_INTERVAL_MS).toInt()
            for (step in 1..totalSteps) {
                delay(MONITOR_POLL_INTERVAL_MS)
                if (isTerminalState) return@launch

                if (step == 6) {
                    CardDispatchCoordinator.updateSilentLoginState(
                        SilentLoginState.Connecting(
                            code = activeCode,
                            networkName = activeNetworkName,
                            phaseText = "⏳ جاري قراءة رد البوابة..."
                        )
                    )
                }

                inspectForImmediateErrors(wv)
            }

            if (isTerminalState) return@launch

            // 10 seconds elapsed with no error -> Reload the portal page in background to confirm real state
            isVerificationReloading = true
            CardDispatchCoordinator.updateSilentLoginState(
                SilentLoginState.Connecting(
                    code = activeCode,
                    networkName = activeNetworkName,
                    phaseText = "🔄 جاري تحديث البوابة للتأكد من الاتصال..."
                )
            )
            startSilentForeground("🔄 جاري تحديث البوابة للتأكد من الاتصال...")

            val signal = CompletableDeferred<String>()
            reloadFinishedSignal = signal

            val currentUrl = wv.url.orEmpty()
            if (currentUrl.isNotBlank() &&
                !currentUrl.equals("about:blank", ignoreCase = true) &&
                !currentUrl.startsWith(WifiPortalHelper.CAPTIVE_PROBE_URL, ignoreCase = true)
            ) {
                wv.reload()
            } else {
                wv.loadUrl(WifiPortalHelper.resolvePortalStartUrl(this@SilentPortalLoginService))
            }

            withTimeoutOrNull(RELOAD_WAIT_TIMEOUT_MS) {
                signal.await()
            }
            // Allow post-reload scripts/tables a moment to settle
            delay(500L)
            if (isTerminalState) return@launch

            verifyPostReloadState(wv)
        }
    }

    private fun inspectForImmediateErrors(wv: WebView?) {
        if (isTerminalState || isVerificationReloading || wv == null) return
        wv.evaluateJavascript(WifiPortalHelper.buildSilentInspectorScript()) { raw ->
            if (isTerminalState || isVerificationReloading) return@evaluateJavascript
            val json = parseJsonFromJs(raw) ?: return@evaluateJavascript
            val alertMessage = json.optString("alertMessage", "").trim()
            val errorMessage = json.optString("errorMessage", "").trim()

            val literalError = errorMessage.ifBlank { alertMessage }
            if (literalError.isNotBlank()) {
                handleError(literalError)
            }
        }
    }

    private suspend fun verifyPostReloadState(wv: WebView) {
        if (isTerminalState) return

        val inspectorSignal = CompletableDeferred<JSONObject?>()
        wv.evaluateJavascript(WifiPortalHelper.buildSilentInspectorScript()) { raw ->
            inspectorSignal.complete(parseJsonFromJs(raw))
        }
        val json = withTimeoutOrNull(3_000L) { inspectorSignal.await() }
        if (isTerminalState) return

        val hasLoginInput = json?.optBoolean("hasLoginInput", true) ?: true
        val hasLogoutButton = json?.optBoolean("hasLogoutButton", false) ?: false
        val hasBalanceKeywords = json?.optBoolean("hasBalanceKeywords", false) ?: false
        val hasErrorKeywords = json?.optBoolean("hasErrorKeywords", false) ?: false
        val errorMessage = json?.optString("errorMessage", "")?.trim().orEmpty()
        val alertMessage = json?.optString("alertMessage", "")?.trim().orEmpty()
        val statusDetails = json?.optString("statusDetails", "")?.trim().orEmpty()
        val remainingBalanceRaw = json?.optString("remainingBalanceRaw", "")?.trim().orEmpty()
        val remainingTimeRaw = json?.optString("remainingTimeRaw", "")?.trim().orEmpty()
        val balanceText = WifiPortalHelper.formatExtractedBalance(remainingBalanceRaw)
        val timeLeftText = WifiPortalHelper.formatExtractedTimeLeft(remainingTimeRaw)
        val pageUrl = json?.optString("url", wv.url.orEmpty()).orEmpty()

        val literalError = errorMessage.ifBlank { alertMessage }
        if (literalError.isNotBlank()) {
            handleError(literalError)
            return
        }

        if (hasErrorKeywords) {
            handleError("⚠️ لم يتم تسجيل الدخول، يرجى التحقق من الكرت أو الشبكة")
            return
        }

        val urlLooksLikeStatus = WifiPortalHelper.isBalanceOrStatusUrl(pageUrl)
        val hasStatusPageDom = hasLogoutButton || hasBalanceKeywords || statusDetails.isNotBlank()

        if (hasLoginInput && !hasLogoutButton) {
            // Reloaded page is still asking for voucher code login
            handleError("⚠️ لم يتم تسجيل الدخول، يرجى التحقق من الكرت أو الشبكة")
            return
        }

        val realInternetConfirmed = WifiPortalHelper.checkRealInternetAccess(this)
        if (isTerminalState) return

        if ((urlLooksLikeStatus || hasStatusPageDom || realInternetConfirmed) && !hasLoginInput) {
            handleSuccess(
                balanceText = balanceText,
                timeLeftText = timeLeftText,
                statusDetails = statusDetails
            )
        } else {
            handleError("⚠️ لم يتم تسجيل الدخول، يرجى التحقق من الكرت أو الشبكة")
        }
    }

    private fun handleSuccess(
        balanceText: String,
        timeLeftText: String,
        statusDetails: String
    ) {
        if (isTerminalState) return
        isTerminalState = true
        timeoutJob?.cancel()
        monitoringJob?.cancel()

        val hasBalanceInfo = balanceText.isNotBlank() || timeLeftText.isNotBlank()
        val successTitle = if (hasBalanceInfo) {
            "✅ تم الاتصال بالشبكة"
        } else {
            "✅ تم الاتصال بالشبكة بنجاح"
        }

        CardDispatchCoordinator.markPortalLoginSuccess(this, activeCode)
        CardDispatchCoordinator.updateSilentLoginState(
            SilentLoginState.Success(
                code = activeCode,
                networkName = activeNetworkName,
                balanceText = balanceText,
                timeLeftText = timeLeftText,
                statusDetails = statusDetails
            )
        )
        stopService(Intent(this, OverlayBubbleService::class.java))
        startSilentForeground(successTitle)
        postExpandedSuccessNotification(
            title = successTitle,
            balanceText = balanceText,
            timeLeftText = timeLeftText
        )

        lifecycleScope.launch {
            val app = applicationContext as? KartiApplication
            app?.settingsDataStore?.saveLastBalanceInfo(
                balanceText = balanceText,
                timeLeftText = timeLeftText,
                networkName = activeNetworkName,
                cardCode = activeCode
            )
            val vibrate = app?.settingsDataStore?.settingsFlow?.first()?.vibrationEnabled ?: true
            if (vibrate) {
                PermissionHelper.triggerSuccessVibration(this@SilentPortalLoginService)
            }
            if (!PermissionHelper.isOverlayGranted(this@SilentPortalLoginService)) {
                val toastMsg = buildString {
                    append(successTitle)
                    if (balanceText.isNotBlank()) {
                        append("\n📦 رصيدك الحالي: ")
                        append(balanceText)
                    }
                    if (timeLeftText.isNotBlank()) {
                        append("\n⏳ الصلاحية المتبقية: ")
                        append(timeLeftText)
                    }
                }
                Toast.makeText(
                    this@SilentPortalLoginService,
                    toastMsg,
                    Toast.LENGTH_LONG
                ).show()
            }
            autoFinishJob?.cancel()
            autoFinishJob = launch {
                delay(SUCCESS_DISMISS_DELAY_MS)
                CardDispatchCoordinator.clearSilentLoginState()
                stopSelf()
            }
        }
    }

    private fun postExpandedSuccessNotification(
        title: String,
        balanceText: String,
        timeLeftText: String
    ) {
        if (!PermissionHelper.isNotificationGranted(this)) return
        val notificationManager = getSystemService(NotificationManager::class.java) ?: return

        val openAppIntent = PendingIntent.getActivity(
            this,
            215,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val summaryLine = when {
            balanceText.isNotBlank() -> "📦 رصيدك الحالي: $balanceText"
            timeLeftText.isNotBlank() -> "⏳ الصلاحية المتبقية: $timeLeftText"
            else -> "الكود: $activeCode"
        }

        val expandedBody = buildString {
            if (balanceText.isNotBlank()) {
                append("📦 رصيدك الحالي: ")
                append(balanceText)
            }
            if (timeLeftText.isNotBlank()) {
                if (isNotEmpty()) append('\n')
                append("⏳ الصلاحية المتبقية: ")
                append(timeLeftText)
            }
            if (activeNetworkName.isNotBlank()) {
                if (isNotEmpty()) append('\n')
                append("الشبكة: ")
                append(activeNetworkName)
            }
            if (isEmpty()) {
                append("تم تأكيد الاتصال بالإنترنت بالكود: ")
                append(activeCode)
            } else {
                append('\n')
                append("الكود: ")
                append(activeCode)
            }
        }

        val notification = NotificationCompat.Builder(this, KartiApplication.CHANNEL_PORTAL_ALERT)
            .setSmallIcon(R.mipmap.ic_launcher_round)
            .setContentTitle(title)
            .setContentText(summaryLine)
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .setBigContentTitle(title)
                    .bigText(expandedBody)
            )
            .setContentIntent(openAppIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()

        runCatching {
            notificationManager.notify(RESULT_NOTIFICATION_ID, notification)
        }
    }

    private fun handleError(message: String) {
        if (isTerminalState) return
        isTerminalState = true
        timeoutJob?.cancel()
        monitoringJob?.cancel()

        CardDispatchCoordinator.updateSilentLoginState(
            SilentLoginState.Error(code = activeCode, message = message)
        )
        startSilentForeground(message)

        if (!PermissionHelper.isOverlayGranted(this)) {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }

        autoFinishJob?.cancel()
        autoFinishJob = lifecycleScope.launch {
            delay(ERROR_DISMISS_DELAY_MS)
            CardDispatchCoordinator.clearSilentLoginState()
            stopSelf()
        }
    }

    private fun parseJsonFromJs(raw: String?): JSONObject? {
        val cleaned = raw?.trim()?.let {
            if (it.startsWith("\"") && it.endsWith("\"")) {
                runCatching { JSONObject("{\"v\":$it}").getString("v") }.getOrDefault(it)
            } else {
                it
            }
        } ?: return null
        return runCatching { JSONObject(cleaned) }.getOrNull()
    }

    private fun containsNegativeHint(lower: String): Boolean {
        return listOf(
            "خطأ", "خاطئ", "غير صحيح", "منتهي", "انتهى", "انتهت", "نفذ", "نفاد",
            "مستخدم", "محظور", "معطل", "فشل", "error", "invalid", "expired", "wrong",
            "failed", "limit", "already", "denied", "not found"
        ).any { lower.contains(it) }
    }

    private fun destroyHiddenWebViewOnly() {
        webView?.let { wv ->
            runCatching {
                wv.stopLoading()
                wv.destroy()
            }
        }
        webView = null
        hiddenWebContainer?.let { container ->
            runCatching { windowManager?.removeViewImmediate(container) }
        }
        hiddenWebContainer = null
    }

    override fun onDestroy() {
        timeoutJob?.cancel()
        monitoringJob?.cancel()
        autoFinishJob?.cancel()
        reloadFinishedSignal?.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        destroyHiddenWebViewOnly()
        statusPillView?.let { pill ->
            runCatching { windowManager?.removeViewImmediate(pill) }
        }
        statusPillView = null
        WifiPortalHelper.unbindProcessNetwork(this)
        store.clear()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_CARD_CODE = "extra_card_code"
        const val EXTRA_NETWORK_NAME = "extra_network_name"
        private const val NOTIFICATION_ID = 4003
        private const val RESULT_NOTIFICATION_ID = 4004
        private const val MONITOR_WINDOW_MS = 10_000L
        private const val MONITOR_POLL_INTERVAL_MS = 500L
        private const val RELOAD_WAIT_TIMEOUT_MS = 6_000L
        private const val LOGIN_TIMEOUT_MS = 32_000L
        private const val SUCCESS_DISMISS_DELAY_MS = 6_000L
        private const val ERROR_DISMISS_DELAY_MS = 6_000L
    }
}
