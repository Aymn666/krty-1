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
import com.example.data.local.LastCardByProviderStore
import com.example.data.local.PortalSaveVerificationInput
import com.example.data.local.SaveLastCardOutcome
import com.example.session.LoginAttempt
import com.example.session.LoginAttemptManager
import com.example.session.LoginFailureReason
import com.example.session.LoginResult
import com.example.session.LoginVerificationEvidence
import com.example.session.NetworkIdentityNormalizer
import com.example.session.PortalErrorClassifier
import com.example.session.diagnostics.LastCardDiagnosticStore
import com.example.session.diagnostics.LastCardIdentitySource
import com.example.session.diagnostics.LastCardSaveRejectedReason
import com.example.session.diagnostics.LastCardSaveResultStatus
import com.example.session.diagnostics.LastCardSuccessEvidence
import com.example.session.diagnostics.SilentLoginShadowDiagnosticStore
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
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
 * Background foreground-service that unifies Silent Login with Preview Login
 * (PortalBrowserActivity):
 * 1) Uses the exact same hidden off-screen WebView setup, gateway discovery,
 *    and immediate buildAutoFillAndSubmitScript(code, autoClick = true) injection.
 * 2) Immediately after clicking login, waits 3 seconds, then forces a real uncached
 *    WebView page reload to fetch the live MikroTik portal state.
 * 3) Inspects the reloaded DOM cleanly (no mocking): displays the extracted remaining
 *    balance/time card on success, or the exact verbatim error message from the page on failure.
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

    internal data class AttemptSnapshot(
        val attemptId: Long,
        val fixedCardCode: String,
        val fixedSsid: String,
        val fixedProviderKey: String,
        val fixedSessionId: String,
        val identitySource: LastCardIdentitySource,
        val portalHostEvidence: String = "",
        val latestResolvedSsid: String = ""
    )

    private var activeCode: String = ""
    private var activeNetworkName: String = ""
    private var attemptSeq: Long = 0L
    private var currentAttemptSnapshot: AttemptSnapshot? = null
    private var initialLoginUrl: String? = null
    private var currentUrl: String = ""
    private var capturedJsAlert: String = ""
    private var usedProbeFallback = false
    private var injectionAttempts = 0
    private var hasSubmittedCode = false
    private var isPageLoading = true
    private var isVerificationReloading = false
    private var hasStartedVerificationReload = false
    private var reloadFinishedSignal: CompletableDeferred<String>? = null
    private var isTerminalState = false
    private var currentShadowHandle: SilentLoginAttemptShadowBridge.ShadowAttemptHandle? = null
    private var lastObservedInternetCheckPassed: Boolean? = null
    private var lastObservedHasStatusDom: Boolean = false
    private var lastObservedHasLogoutControl: Boolean = false
    private var lastObservedHasBalanceData: Boolean = false
    private var lastObservedIsKnownSuccessUrl: Boolean = false

    private var sessionObserverJob: Job? = null
    private var reloadFlowJob: Job? = null
    private var retryInjectJob: Job? = null
    private var timeoutJob: Job? = null
    private var saveAndFinalizeJob: Job? = null
    private var autoFinishJob: Job? = null
    private val executedSideEffectAttemptIds = ConcurrentHashMap.newKeySet<String>()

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
        val candidateAttemptSeq = attemptSeq + 1
        val frozenAttempt = freezeAttemptSnapshot(
            context = applicationContext,
            attemptId = candidateAttemptSeq,
            cardCode = code,
            fallbackSsid = networkExtra
        )
        val shadowHandle = SilentLoginAttemptShadowBridge.onAttemptStarted(
            context = applicationContext,
            serviceAttemptSeq = candidateAttemptSeq,
            cardCode = frozenAttempt.fixedCardCode,
            fixedSsid = frozenAttempt.fixedSsid,
            fixedProviderKey = frozenAttempt.fixedProviderKey,
            portalUrlOrHost = frozenAttempt.portalHostEvidence
        )
        if (shadowHandle.rejectedByPolicy) {
            return START_NOT_STICKY
        }

        attemptSeq = candidateAttemptSeq
        currentAttemptSnapshot = frozenAttempt
        activeCode = frozenAttempt.fixedCardCode
        activeNetworkName = frozenAttempt.fixedSsid
        currentShadowHandle = shadowHandle

        startLoginAttempt()
        return START_NOT_STICKY
    }

    private fun startLoginAttempt() {
        sessionObserverJob?.cancel()
        reloadFlowJob?.cancel()
        retryInjectJob?.cancel()
        timeoutJob?.cancel()
        saveAndFinalizeJob?.cancel()
        autoFinishJob?.cancel()
        reloadFinishedSignal?.cancel()
        reloadFinishedSignal = null
        mainHandler.removeCallbacksAndMessages(null)

        initialLoginUrl = null
        currentUrl = ""
        capturedJsAlert = ""
        usedProbeFallback = false
        injectionAttempts = 0
        hasSubmittedCode = false
        isPageLoading = true
        isVerificationReloading = false
        hasStartedVerificationReload = false
        isTerminalState = false
        lastObservedInternetCheckPassed = null
        lastObservedHasStatusDom = false
        lastObservedHasLogoutControl = false
        lastObservedHasBalanceData = false
        lastObservedIsKnownSuccessUrl = false

        observeNetworkSessionDuringAttempt(attemptSeq)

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

        val cbSeq = attemptSeq
        val cbHandle = currentShadowHandle
        timeoutJob = lifecycleScope.launch {
            delay(LOGIN_TIMEOUT_MS)
            if (cbSeq != attemptSeq) {
                SilentLoginAttemptShadowBridge.onStaleCallbackObserved(
                    context = applicationContext,
                    handle = cbHandle,
                    stage = "timeout"
                )
                return@launch
            }
            if (!isTerminalState) {
                handleError(
                    message = "انتهت مهلة انتظار استجابة البوابة",
                    explicitReason = LoginFailureReason.TIMEOUT
                )
            }
        }
    }

    private fun observeNetworkSessionDuringAttempt(boundAttemptSeq: Long) {
        sessionObserverJob?.cancel()
        val repo = KartiApplication.fromOrNull(applicationContext)?.networkSessionRepository ?: return
        sessionObserverJob = lifecycleScope.launch {
            repo.currentSession.collect { session ->
                if (boundAttemptSeq != attemptSeq || isTerminalState) return@collect
                if (session.isWifiConnected && !session.isSsidMissing) {
                    val cleanSsid = LastCardByProviderStore.cleanRawSsid(session.ssid)
                    val provider = session.providerKey.trim()
                        .takeIf { it.isNotBlank() && !NetworkIdentityNormalizer.isPortalUrlOrHost(it) }
                        ?.uppercase(java.util.Locale.ROOT)
                        ?: LastCardByProviderStore.getProviderKey(cleanSsid)
                    if (cleanSsid.isNotBlank() && provider.isNotBlank()) {
                        activeNetworkName = cleanSsid
                        val existing = currentAttemptSnapshot
                        if (existing != null && existing.attemptId == boundAttemptSeq) {
                            currentAttemptSnapshot = existing.copy(
                                fixedSsid = existing.fixedSsid.ifBlank { cleanSsid },
                                fixedProviderKey = existing.fixedProviderKey.ifBlank { provider },
                                fixedSessionId = session.sessionId.ifBlank { existing.fixedSessionId },
                                identitySource = if (existing.fixedSsid.isBlank()) {
                                    LastCardIdentitySource.NETWORK_SESSION
                                } else {
                                    existing.identitySource
                                },
                                portalHostEvidence = existing.portalHostEvidence.ifBlank {
                                    NetworkIdentityNormalizer.extractPortalHostForEvidence(session.portalUrl)
                                },
                                latestResolvedSsid = cleanSsid
                            )
                        }
                    }
                }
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
                                    if (!isTerminalState) {
                                        SilentLoginAttemptShadowBridge.onNeedsUserActionObserved(
                                            context = applicationContext,
                                            handle = currentShadowHandle,
                                            currentServiceAttemptSeq = attemptSeq,
                                            reason = LoginFailureReason.UNKNOWN,
                                            userMessage = "فتح المستخدم بوابة الدخول يدوياً",
                                            portalUrlOrHost = currentUrl
                                        )
                                    }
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
                                    if (!isTerminalState) {
                                        SilentLoginAttemptShadowBridge.onCancelledObserved(
                                            context = applicationContext,
                                            handle = currentShadowHandle,
                                            currentServiceAttemptSeq = attemptSeq,
                                            cancelReason = "user_dismissed_pill"
                                        )
                                    }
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
        currentUrl = startUrl
        val wvSeq = attemptSeq
        val wvHandle = currentShadowHandle
        val density = resources.displayMetrics.density
        val viewportWidthPx = (390 * density).toInt().coerceAtLeast(720)
        val viewportHeightPx = (640 * density).toInt().coerceAtLeast(1080)

        val wv = WebView(this).apply {
            WifiPortalHelper.configurePortalWebView(this)
            onResume()
            resumeTimers()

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
                    if (hasSubmittedCode && alertText.isNotBlank()) {
                        capturedJsAlert = alertText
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
                    if (isVerificationReloading) {
                        hasStartedVerificationReload = true
                    }
                    if (!url.isNullOrBlank()) {
                        currentUrl = url
                        if (initialLoginUrl == null && !WifiPortalHelper.isBalanceOrStatusUrl(url)) {
                            initialLoginUrl = url
                        }
                    }
                }

                override fun onFormResubmission(
                    view: WebView?,
                    dontResend: Message?,
                    resend: Message?
                ) {
                    // During verification reload, convert POST resubmission into a fresh GET reload
                    // so MikroTik returns the current live status/login page instead of double-POSTing.
                    dontResend?.sendToTarget()
                    if (isVerificationReloading && view != null) {
                        val target = view.url?.takeIf {
                            it.startsWith("http", ignoreCase = true) &&
                                !it.startsWith(WifiPortalHelper.CAPTIVE_PROBE_URL, ignoreCase = true)
                        } ?: WifiPortalHelper.resolvePortalStartUrl(this@SilentPortalLoginService)
                        view.post { view.loadUrl(target) }
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (wvSeq != attemptSeq) {
                        SilentLoginAttemptShadowBridge.onStaleCallbackObserved(
                            context = applicationContext,
                            handle = wvHandle,
                            stage = "page_finished"
                        )
                        return
                    }
                    isPageLoading = false
                    if (!url.isNullOrBlank()) {
                        currentUrl = url
                    }
                    if (isTerminalState) {
                        return
                    }

                    if (isVerificationReloading) {
                        if (hasStartedVerificationReload) {
                            reloadFinishedSignal?.complete(url.orEmpty())
                        }
                        return
                    }

                    // Install non-blocking alert hook + pre-submit snapshot in FIFO order
                    view?.evaluateJavascript(WifiPortalHelper.buildPrepareSilentSessionScript(), null)

                    if (!hasSubmittedCode) {
                        tryInjectSilentCode(view)
                    }
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    super.onReceivedError(view, request, error)
                    if (request?.isForMainFrame == true) {
                        if (wvSeq != attemptSeq) {
                            SilentLoginAttemptShadowBridge.onStaleCallbackObserved(
                                context = applicationContext,
                                handle = wvHandle,
                                stage = "received_error"
                            )
                            return
                        }
                        if (isTerminalState) {
                            return
                        }
                        if (isVerificationReloading) {
                            reloadFinishedSignal?.complete(view?.url.orEmpty())
                            return
                        }
                        if (!usedProbeFallback) {
                            usedProbeFallback = true
                            WifiPortalHelper.bindToWifiNetwork(this@SilentPortalLoginService)
                            SilentLoginAttemptShadowBridge.onLoadingPortal(
                                context = applicationContext,
                                handle = wvHandle,
                                currentServiceAttemptSeq = attemptSeq,
                                portalUrlOrHost = WifiPortalHelper.CAPTIVE_PROBE_URL
                            )
                            view?.loadUrl(WifiPortalHelper.CAPTIVE_PROBE_URL)
                        } else {
                            handleError(
                                message = "تعذر الوصول لبوابة الشبكة",
                                explicitReason = LoginFailureReason.PORTAL_UNREACHABLE
                            )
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
            // Keep alpha = 0f at WindowManager level (hidden off user view) while
            // CSS computed styles inside the WebView preserve real viewport bounds.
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
            // Without overlay permission, assign explicit viewport bounds so DOM elements have rect > 0.
            wv.measure(
                View.MeasureSpec.makeMeasureSpec(viewportWidthPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(viewportHeightPx, View.MeasureSpec.EXACTLY)
            )
            wv.layout(0, 0, viewportWidthPx, viewportHeightPx)
        }

        SilentLoginAttemptShadowBridge.onLoadingPortal(
            context = applicationContext,
            handle = wvHandle,
            currentServiceAttemptSeq = attemptSeq,
            portalUrlOrHost = startUrl
        )
        wv.loadUrl(startUrl)
    }

    /**
     * Exact same fast code-filling and login-clicking logic used by Preview Login (PortalBrowserActivity).
     */
    private fun tryInjectSilentCode(view: WebView?) {
        if (isTerminalState || hasSubmittedCode) return
        val wv = view ?: return
        if (injectionAttempts >= 3) return

        injectionAttempts++
        val attempt = currentAttemptSnapshot ?: freezeAttemptSnapshot(
            context = applicationContext,
            attemptId = attemptSeq,
            cardCode = activeCode,
            fallbackSsid = activeNetworkName
        ).also { currentAttemptSnapshot = it }
        // Refresh network identity right before injecting if session gained a verified SSID.
        val refreshedBeforeSubmit = freezeAttemptSnapshot(
            context = applicationContext,
            attemptId = attempt.attemptId,
            cardCode = attempt.fixedCardCode,
            fallbackSsid = attempt.latestResolvedSsid.ifBlank { attempt.fixedSsid }
        ).let { fresh ->
            val bestLatest = fresh.latestResolvedSsid.ifBlank { attempt.latestResolvedSsid }
            if (bestLatest.isNotBlank() && fresh.latestResolvedSsid != bestLatest) {
                fresh.copy(latestResolvedSsid = bestLatest)
            } else {
                fresh
            }
        }
        currentAttemptSnapshot = refreshedBeforeSubmit
        if (refreshedBeforeSubmit.fixedSsid.isNotBlank()) {
            activeNetworkName = refreshedBeforeSubmit.fixedSsid
        }

        val cbSeq = refreshedBeforeSubmit.attemptId
        val cbHandle = currentShadowHandle
        val script = WifiPortalHelper.buildAutoFillAndSubmitScript(
            code = refreshedBeforeSubmit.fixedCardCode,
            autoClick = true
        )
        wv.evaluateJavascript(script) { raw ->
            if (cbSeq != attemptSeq) {
                SilentLoginAttemptShadowBridge.onStaleCallbackObserved(
                    context = applicationContext,
                    handle = cbHandle,
                    stage = "inject_js"
                )
                return@evaluateJavascript
            }
            if (isTerminalState) {
                SilentLoginAttemptShadowBridge.onTerminalCallbackIgnored(
                    context = applicationContext,
                    handle = cbHandle,
                    stage = "inject_js"
                )
                return@evaluateJavascript
            }
            if (hasSubmittedCode) return@evaluateJavascript
            val json = parseJsonFromJs(raw) ?: return@evaluateJavascript
            val filled = json.optBoolean("filled", false)
            val submitted = json.optBoolean("submitted", false)

            if (filled && submitted) {
                SilentLoginAttemptShadowBridge.onFormDetectedAndFilled(
                    context = applicationContext,
                    handle = cbHandle,
                    currentServiceAttemptSeq = attemptSeq,
                    formDetected = true,
                    codeFilled = true,
                    portalUrlOrHost = currentUrl
                )
                SilentLoginAttemptShadowBridge.onSubmitting(
                    context = applicationContext,
                    handle = cbHandle,
                    currentServiceAttemptSeq = attemptSeq,
                    portalUrlOrHost = currentUrl
                )
                hasSubmittedCode = true
                startThreeSecondWaitAndForceReload(wv)
            } else if (filled && !submitted) {
                SilentLoginAttemptShadowBridge.onFormDetectedAndFilled(
                    context = applicationContext,
                    handle = cbHandle,
                    currentServiceAttemptSeq = attemptSeq,
                    formDetected = true,
                    codeFilled = true,
                    portalUrlOrHost = currentUrl
                )
                if (!isPageLoading && injectionAttempts >= 3) {
                    handleError(
                        message = "تم تعبئة الكود لكن تعذر الضغط على زر الدخول تلقائياً",
                        explicitReason = LoginFailureReason.SUBMIT_BUTTON_NOT_FOUND
                    )
                } else if (!isPageLoading) {
                    scheduleRetryInject(wv)
                }
            } else if (!isPageLoading) {
                if (injectionAttempts >= 3) {
                    // Check if the portal already opened an active session/status page directly (no login form needed)
                    lifecycleScope.launch {
                        if (cbSeq != attemptSeq) {
                            SilentLoginAttemptShadowBridge.onStaleCallbackObserved(
                                context = applicationContext,
                                handle = cbHandle,
                                stage = "mac_check"
                            )
                            return@launch
                        }
                        val snap = evaluateInspectorOnce(wv)
                        val bodySnippet = evaluateVisibleBodySnippet(wv)
                        val initialCheck = evaluateAlreadyAuthenticatedState(
                            wasActuallySubmitted = hasSubmittedCode,
                            snap = snap,
                            bodySnippet = bodySnippet,
                            fallbackPageUrl = currentUrl
                        )
                        val sessionHandle = KartiApplication.fromOrNull(applicationContext)
                            ?.networkSessionRepository
                            ?.currentSession
                            ?.value
                            ?.networkHandle ?: -1L
                        val finalCheck = if (snap != null &&
                            !initialCheck.jsInspectorFailed &&
                            !initialCheck.isAlreadyAuthenticated &&
                            !initialCheck.hasBlockingPortalError &&
                            !initialCheck.hasVisibleLoginForm
                        ) {
                            val wifiCheck = WifiPortalHelper.inspectWifiInternetAccess(
                                context = this@SilentPortalLoginService,
                                expectedNetworkHandle = sessionHandle
                            )
                            lastObservedInternetCheckPassed = wifiCheck.probePassed
                            evaluateAlreadyAuthenticatedState(
                                wasActuallySubmitted = hasSubmittedCode,
                                snap = snap,
                                bodySnippet = bodySnippet,
                                fallbackPageUrl = currentUrl,
                                realInternetConfirmed = wifiCheck.probePassed,
                                isValidatedWifiSameNetwork = wifiCheck.isValidatedSameWifi
                            )
                        } else {
                            initialCheck
                        }
                        if (cbSeq != attemptSeq) {
                            SilentLoginAttemptShadowBridge.onStaleCallbackObserved(
                                context = applicationContext,
                                handle = cbHandle,
                                stage = "mac_check_post"
                            )
                            return@launch
                        }
                        if (isTerminalState) {
                            SilentLoginAttemptShadowBridge.onTerminalCallbackIgnored(
                                context = applicationContext,
                                handle = cbHandle,
                                stage = "mac_check_post"
                            )
                            return@launch
                        }
                        if (finalCheck.isAlreadyAuthenticated) {
                            handleAlreadyAuthenticated(
                                check = finalCheck,
                                inspectorSucceeded = snap != null && !finalCheck.jsInspectorFailed
                            )
                        } else {
                            if (finalCheck.hasVisibleLoginForm) {
                                SilentLoginAttemptShadowBridge.onFormDetectedAndFilled(
                                    context = applicationContext,
                                    handle = cbHandle,
                                    currentServiceAttemptSeq = attemptSeq,
                                    formDetected = true,
                                    codeFilled = false,
                                    portalUrlOrHost = currentUrl
                                )
                            }
                            handleError(
                                message = "لم يُعثر على حقل الكرت في البوابة",
                                explicitReason = LoginFailureReason.FORM_NOT_FOUND
                            )
                        }
                    }
                } else {
                    scheduleRetryInject(wv)
                }
            }
        }
    }

    private fun scheduleRetryInject(wv: WebView) {
        retryInjectJob?.cancel()
        val cbSeq = attemptSeq
        val cbHandle = currentShadowHandle
        retryInjectJob = lifecycleScope.launch {
            delay(350L)
            if (cbSeq != attemptSeq) {
                SilentLoginAttemptShadowBridge.onStaleCallbackObserved(
                    context = applicationContext,
                    handle = cbHandle,
                    stage = "retry_inject"
                )
                return@launch
            }
            if (!isTerminalState && !hasSubmittedCode && !isPageLoading) {
                tryInjectSilentCode(wv)
            }
        }
    }

    /**
     * Strict 3-second rule + Forced Real Reload:
     * 1) Wait exactly 3 seconds after programmatic login submission.
     * 2) Snapshot pre-reload DOM state silently (only to preserve any literal error text in case
     *    a MikroTik error disappears upon GET reload), without interrupting the reload.
     * 3) Force a real uncached WebView reload (webView.reload()) to pull live server state.
     * 4) Inspect the reloaded DOM & real status/balance/errors.
     */
    private fun startThreeSecondWaitAndForceReload(wv: WebView) {
        reloadFlowJob?.cancel()
        val cbSeq = attemptSeq
        val cbHandle = currentShadowHandle
        reloadFlowJob = lifecycleScope.launch {
            delay(POST_SUBMIT_WAIT_MS)
            if (cbSeq != attemptSeq) {
                SilentLoginAttemptShadowBridge.onStaleCallbackObserved(
                    context = applicationContext,
                    handle = cbHandle,
                    stage = "post_submit_wait"
                )
                return@launch
            }
            if (isTerminalState) return@launch

            val preReloadSnapshot = evaluateInspectorOnce(wv)
            if (cbSeq != attemptSeq) {
                SilentLoginAttemptShadowBridge.onStaleCallbackObserved(
                    context = applicationContext,
                    handle = cbHandle,
                    stage = "pre_reload_inspector"
                )
                return@launch
            }
            if (isTerminalState) return@launch

            isVerificationReloading = true
            hasStartedVerificationReload = false
            SilentLoginAttemptShadowBridge.onVerifying(
                context = applicationContext,
                handle = cbHandle,
                currentServiceAttemptSeq = attemptSeq,
                movedAwayFromLogin = false,
                internetCheckPassed = null,
                portalUrlOrHost = currentUrl
            )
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

            wv.settings.cacheMode = WebSettings.LOAD_NO_CACHE
            val liveUrl = wv.url.orEmpty()
            if (liveUrl.isNotBlank() &&
                !liveUrl.equals("about:blank", ignoreCase = true) &&
                !liveUrl.startsWith(WifiPortalHelper.CAPTIVE_PROBE_URL, ignoreCase = true)
            ) {
                wv.reload()
            } else {
                wv.loadUrl(WifiPortalHelper.resolvePortalStartUrl(this@SilentPortalLoginService))
            }

            withTimeoutOrNull(RELOAD_WAIT_TIMEOUT_MS) {
                signal.await()
            }
            wv.settings.cacheMode = WebSettings.LOAD_DEFAULT
            delay(POST_RELOAD_SETTLE_MS)
            if (cbSeq != attemptSeq) {
                SilentLoginAttemptShadowBridge.onStaleCallbackObserved(
                    context = applicationContext,
                    handle = cbHandle,
                    stage = "post_reload_settle"
                )
                return@launch
            }
            if (isTerminalState) return@launch

            verifyPostReloadState(wv, preReloadSnapshot, cbSeq)
        }
    }

    private suspend fun evaluateInspectorOnce(wv: WebView): JSONObject? {
        val signal = CompletableDeferred<JSONObject?>()
        wv.evaluateJavascript(WifiPortalHelper.buildSilentInspectorScript()) { raw ->
            signal.complete(parseJsonFromJs(raw))
        }
        return withTimeoutOrNull(3_000L) { signal.await() }
    }

    private suspend fun evaluateVisibleBodySnippet(wv: WebView): String {
        val signal = CompletableDeferred<String>()
        wv.evaluateJavascript(
            "(function(){try{return (document.body&&document.body.innerText)?document.body.innerText.slice(0,1600):'';}catch(e){return '';}})()"
        ) { raw ->
            val cleaned = raw?.trim()?.let {
                if (it.startsWith("\"") && it.endsWith("\"")) {
                    runCatching { JSONObject("{\"v\":$it}").getString("v") }.getOrDefault("")
                } else it
            }.orEmpty()
            signal.complete(cleaned)
        }
        return withTimeoutOrNull(1_500L) { signal.await() }.orEmpty()
    }

    private suspend fun verifyPostReloadState(
        wv: WebView,
        preReloadJson: JSONObject?,
        boundSeq: Long = attemptSeq
    ) {
        if (boundSeq != attemptSeq || isTerminalState) return

        var json = evaluateInspectorOnce(wv)
        if (boundSeq != attemptSeq || isTerminalState) return

        var pageUrl = json?.optString("url", wv.url.orEmpty()).orEmpty()
        // Stock MikroTik /alogin.html redirects to /status via meta-refresh; wait briefly to capture balance if so
        if (pageUrl.contains("alogin", ignoreCase = true) &&
            json?.optString("remainingBalanceRaw", "").isNullOrBlank()
        ) {
            delay(1_500L)
            if (boundSeq != attemptSeq || isTerminalState) return
            val updated = evaluateInspectorOnce(wv)
            if (updated != null) {
                json = updated
                pageUrl = updated.optString("url", wv.url.orEmpty())
            }
        }

        val bodySnippet = evaluateVisibleBodySnippet(wv)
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
        val isKnownStatusUrl = WifiPortalHelper.isBalanceOrStatusUrl(pageUrl)
        val hasStatusDom = !hasLoginInput && !hasErrorKeywords &&
            (hasLogoutButton || hasBalanceKeywords || statusDetails.isNotBlank())
        val hasDomStrongEvidence = hasStatusDom ||
            hasLogoutButton ||
            balanceText.isNotBlank() ||
            timeLeftText.isNotBlank() ||
            hasBalanceKeywords

        lastObservedHasLogoutControl = hasLogoutButton
        lastObservedHasBalanceData = balanceText.isNotBlank() || timeLeftText.isNotBlank() || hasBalanceKeywords
        lastObservedIsKnownSuccessUrl = isKnownStatusUrl
        lastObservedHasStatusDom = hasStatusDom

        val preReloadError = if (preReloadJson != null && !preReloadJson.optBoolean("hasLogoutButton", false)) {
            preReloadJson.optString("errorMessage", "").trim()
                .ifBlank { preReloadJson.optString("alertMessage", "").trim() }
        } else {
            ""
        }

        val initialDecision = LastCardByProviderStore.evaluatePortalLoginSuccessForSave(
            PortalSaveVerificationInput(
                wasActuallySubmitted = hasSubmittedCode,
                pageUrl = pageUrl,
                hasLoginInput = hasLoginInput,
                bodyText = bodySnippet,
                hasErrorKeywords = hasErrorKeywords || preReloadError.isNotBlank(),
                errorMessage = errorMessage.ifBlank { preReloadError },
                alertMessage = alertMessage.ifBlank { capturedJsAlert },
                hasLogoutControl = hasLogoutButton,
                hasBalanceKeywords = hasBalanceKeywords,
                balanceText = balanceText,
                timeLeftText = timeLeftText,
                isKnownSuccessUrl = isKnownStatusUrl,
                hasVerifiedInternetAccess = false
            )
        )

        // Require at least one strong DOM/logout/balance evidence before accepting pre-probe success.
        // URL redirection alone (/index.html or c.net) must be confirmed via real internet probe.
        if (initialDecision.shouldSave && hasDomStrongEvidence) {
            handleSuccess(
                balanceText = balanceText,
                timeLeftText = timeLeftText,
                statusDetails = statusDetails,
                portalUrl = pageUrl,
                successEvidence = initialDecision.evidence,
                inspectorSucceeded = json != null
            )
            return
        }

        // 2. If login input is gone and no portal error detected, confirm via real end-to-end internet probe
        var finalRejectedReason = if (initialDecision.shouldSave && !hasDomStrongEvidence) {
            LastCardSaveRejectedReason.NO_SUCCESS_EVIDENCE
        } else {
            initialDecision.rejectedReason
        }
        if (!hasLoginInput &&
            initialDecision.rejectedReason != LastCardSaveRejectedReason.PORTAL_ERROR_DETECTED &&
            initialDecision.rejectedReason != LastCardSaveRejectedReason.LOGIN_INPUT_STILL_VISIBLE
        ) {
            val sessionHandle = KartiApplication.fromOrNull(applicationContext)
                ?.networkSessionRepository
                ?.currentSession
                ?.value
                ?.networkHandle ?: -1L
            val realInternetConfirmed = WifiPortalHelper.checkRealInternetAccess(
                context = this,
                expectedNetworkHandle = sessionHandle
            )
            lastObservedInternetCheckPassed = realInternetConfirmed
            if (boundSeq != attemptSeq || isTerminalState) return
            val probeDecision = LastCardByProviderStore.evaluatePortalLoginSuccessForSave(
                PortalSaveVerificationInput(
                    wasActuallySubmitted = hasSubmittedCode,
                    pageUrl = pageUrl,
                    hasLoginInput = hasLoginInput,
                    bodyText = bodySnippet,
                    hasErrorKeywords = hasErrorKeywords || preReloadError.isNotBlank(),
                    errorMessage = errorMessage.ifBlank { preReloadError },
                    alertMessage = alertMessage.ifBlank { capturedJsAlert },
                    hasLogoutControl = hasLogoutButton,
                    hasBalanceKeywords = hasBalanceKeywords,
                    balanceText = balanceText,
                    timeLeftText = timeLeftText,
                    isKnownSuccessUrl = isKnownStatusUrl,
                    hasVerifiedInternetAccess = realInternetConfirmed
                )
            )
            if (probeDecision.shouldSave && realInternetConfirmed) {
                handleSuccess(
                    balanceText = balanceText,
                    timeLeftText = timeLeftText,
                    statusDetails = statusDetails,
                    portalUrl = pageUrl,
                    successEvidence = probeDecision.evidence,
                    inspectorSucceeded = json != null
                )
                return
            }
            finalRejectedReason = if (probeDecision.shouldSave && !realInternetConfirmed) {
                LastCardSaveRejectedReason.NO_SUCCESS_EVIDENCE
            } else {
                probeDecision.rejectedReason
            }
        }

        val literalError = errorMessage
            .ifBlank { alertMessage }
            .ifBlank { preReloadError }
            .ifBlank { capturedJsAlert }

        if (literalError.isNotBlank()) {
            handleError(
                message = literalError,
                explicitReason = LoginFailureReason.UNKNOWN,
                lastCardRejectedReason = finalRejectedReason,
                rejectedPortalUrl = pageUrl
            )
        } else {
            val classifiedFromBody = bodySnippet.takeIf { it.isNotBlank() }?.let {
                PortalErrorClassifier.classifyFailure(
                    explicitReason = LoginFailureReason.UNKNOWN,
                    rawPortalMessage = it
                )
            }
            if (classifiedFromBody != null && classifiedFromBody.reason != LoginFailureReason.UNKNOWN) {
                handleError(
                    message = classifiedFromBody.sanitizedRawMessage.ifBlank { classifiedFromBody.userMessage },
                    explicitReason = classifiedFromBody.reason,
                    lastCardRejectedReason = finalRejectedReason,
                    rejectedPortalUrl = pageUrl
                )
            } else {
                handleError(
                    message = bodySnippet.ifBlank { "unverified_after_submit" },
                    explicitReason = LoginFailureReason.UNVERIFIED_AFTER_SUBMIT,
                    userMessageOverride = "تعذر تأكيد نجاح الدخول",
                    lastCardRejectedReason = finalRejectedReason,
                    rejectedPortalUrl = pageUrl
                )
            }
        }
    }

    internal fun handleSuccess(
        balanceText: String,
        timeLeftText: String,
        statusDetails: String,
        portalUrl: String = currentUrl,
        successEvidence: LastCardSuccessEvidence = LastCardSuccessEvidence.UNKNOWN,
        inspectorSucceeded: Boolean = true
    ) {
        val attempt = currentAttemptSnapshot ?: freezeAttemptSnapshot(
            context = applicationContext,
            attemptId = attemptSeq,
            cardCode = activeCode,
            fallbackSsid = activeNetworkName
        )
        val fixedCode = attempt.fixedCardCode
        val shadowHandle = currentShadowHandle
        val boundSeq = attemptSeq

        val hasStatusDomEvidence = lastObservedHasStatusDom ||
            successEvidence == LastCardSuccessEvidence.STATUS_PAGE
        val hasLogoutEvidence = lastObservedHasLogoutControl ||
            successEvidence == LastCardSuccessEvidence.LOGOUT_CONTROL
        val hasBalanceEvidence = lastObservedHasBalanceData ||
            successEvidence == LastCardSuccessEvidence.BALANCE_DATA ||
            balanceText.isNotBlank() ||
            timeLeftText.isNotBlank()
        val isStatusUrlEvidence = lastObservedIsKnownSuccessUrl ||
            WifiPortalHelper.isBalanceOrStatusUrl(portalUrl)
        val internetEvidence = lastObservedInternetCheckPassed ?: if (
            successEvidence == LastCardSuccessEvidence.INTERNET_ACCESS
        ) {
            true
        } else {
            null
        }

        val transition = SilentLoginAttemptShadowBridge.commitOfficialSuccess(
            context = applicationContext,
            handle = shadowHandle,
            currentServiceAttemptSeq = boundSeq,
            portalUrlOrHost = portalUrl,
            balanceText = balanceText,
            timeLeftText = timeLeftText,
            statusDetails = statusDetails,
            hasStatusPageDom = hasStatusDomEvidence,
            hasLogoutControl = hasLogoutEvidence,
            hasBalanceData = hasBalanceEvidence,
            isKnownSuccessUrl = isStatusUrlEvidence,
            internetCheckPassed = internetEvidence,
            cardCodeToRedact = fixedCode
        )
        if (!transition.accepted || transition.attempt == null || transition.result == null) {
            return
        }

        dispatchOfficialResultSideEffects(
            officialAttempt = transition.attempt,
            officialResult = transition.result,
            serviceAttempt = attempt,
            boundSeq = boundSeq,
            portalUrl = portalUrl,
            successEvidence = successEvidence,
            inspectorSucceeded = inspectorSucceeded
        )
    }

    internal fun handleAlreadyAuthenticated(
        check: AlreadyAuthenticatedCheckResult,
        inspectorSucceeded: Boolean = true
    ) {
        val attempt = currentAttemptSnapshot ?: freezeAttemptSnapshot(
            context = applicationContext,
            attemptId = attemptSeq,
            cardCode = activeCode,
            fallbackSsid = activeNetworkName
        )
        val fixedCode = attempt.fixedCardCode
        val shadowHandle = currentShadowHandle
        val boundSeq = attemptSeq
        val portalUrl = check.pageUrl.ifBlank { currentUrl }

        val transition = SilentLoginAttemptShadowBridge.commitOfficialAlreadyAuthenticated(
            context = applicationContext,
            handle = shadowHandle,
            currentServiceAttemptSeq = boundSeq,
            portalUrlOrHost = portalUrl,
            balanceText = check.balanceText,
            timeLeftText = check.timeLeftText,
            statusDetails = check.statusDetails,
            hasStatusPage = check.hasStatusPage,
            hasLogoutControl = check.hasLogoutControl,
            hasBalanceData = check.hasBalanceData,
            isValidatedWifiSession = check.isValidatedWifiSession,
            internetCheckPassed = check.internetCheckPassed,
            cardCodeToRedact = fixedCode
        )
        if (!transition.accepted || transition.attempt == null || transition.result == null) {
            return
        }

        dispatchOfficialResultSideEffects(
            officialAttempt = transition.attempt,
            officialResult = transition.result,
            serviceAttempt = attempt,
            boundSeq = boundSeq,
            portalUrl = portalUrl,
            alreadyAuthCheck = check,
            inspectorSucceeded = inspectorSucceeded
        )
    }

    internal fun handleError(
        message: String,
        explicitReason: LoginFailureReason = LoginFailureReason.UNKNOWN,
        userMessageOverride: String? = null,
        lastCardRejectedReason: LastCardSaveRejectedReason? = null,
        rejectedPortalUrl: String = currentUrl
    ) {
        val attempt = currentAttemptSnapshot
        val boundSeq = attemptSeq
        val shadowHandle = currentShadowHandle
        val fixedCode = attempt?.fixedCardCode ?: activeCode
        val portalUrl = rejectedPortalUrl.ifBlank { currentUrl }

        val transition = SilentLoginAttemptShadowBridge.commitOfficialFailure(
            context = applicationContext,
            handle = shadowHandle,
            currentServiceAttemptSeq = boundSeq,
            explicitReason = explicitReason,
            rawPortalMessage = message,
            userMessageOverride = userMessageOverride,
            portalUrlOrHost = portalUrl,
            internetCheckPassed = lastObservedInternetCheckPassed,
            cardCodeToRedact = fixedCode
        )
        if (!transition.accepted || transition.attempt == null || transition.result == null) {
            return
        }

        dispatchOfficialResultSideEffects(
            officialAttempt = transition.attempt,
            officialResult = transition.result,
            serviceAttempt = attempt,
            boundSeq = boundSeq,
            portalUrl = portalUrl,
            lastCardRejectedReason = lastCardRejectedReason
        )
    }

    private fun dispatchOfficialResultSideEffects(
        officialAttempt: LoginAttempt,
        officialResult: LoginResult,
        serviceAttempt: AttemptSnapshot?,
        boundSeq: Long,
        portalUrl: String,
        successEvidence: LastCardSuccessEvidence = LastCardSuccessEvidence.UNKNOWN,
        alreadyAuthCheck: AlreadyAuthenticatedCheckResult? = null,
        inspectorSucceeded: Boolean = true,
        lastCardRejectedReason: LastCardSaveRejectedReason? = null
    ) {
        if (!executedSideEffectAttemptIds.add(officialAttempt.attemptId)) {
            SilentLoginAttemptShadowBridge.onTerminalCallbackIgnored(
                context = applicationContext,
                handle = currentShadowHandle,
                stage = "side_effects_dedupe"
            )
            return
        }

        isTerminalState = true
        sessionObserverJob?.cancel()
        timeoutJob?.cancel()
        reloadFlowJob?.cancel()
        retryInjectJob?.cancel()

        when (officialResult) {
            is LoginResult.Success -> {
                executeOfficialSuccessSideEffects(
                    officialAttempt = officialAttempt,
                    officialResult = officialResult,
                    serviceAttempt = serviceAttempt ?: freezeAttemptSnapshot(
                        context = applicationContext,
                        attemptId = boundSeq,
                        cardCode = activeCode,
                        fallbackSsid = activeNetworkName
                    ),
                    boundSeq = boundSeq,
                    portalUrl = portalUrl,
                    successEvidence = successEvidence,
                    inspectorSucceeded = inspectorSucceeded
                )
            }

            is LoginResult.AlreadyAuthenticated -> {
                executeOfficialAlreadyAuthenticatedSideEffects(
                    officialAttempt = officialAttempt,
                    officialResult = officialResult,
                    serviceAttempt = serviceAttempt ?: freezeAttemptSnapshot(
                        context = applicationContext,
                        attemptId = boundSeq,
                        cardCode = activeCode,
                        fallbackSsid = activeNetworkName
                    ),
                    boundSeq = boundSeq,
                    portalUrl = portalUrl,
                    check = alreadyAuthCheck,
                    inspectorSucceeded = inspectorSucceeded
                )
            }

            is LoginResult.Failure -> {
                executeOfficialFailureSideEffects(
                    officialAttempt = officialAttempt,
                    officialResult = officialResult,
                    serviceAttempt = serviceAttempt,
                    boundSeq = boundSeq,
                    portalUrl = portalUrl,
                    lastCardRejectedReason = lastCardRejectedReason
                )
            }

            is LoginResult.NeedsUserAction,
            is LoginResult.Cancelled -> {
                autoFinishJob?.cancel()
                autoFinishJob = lifecycleScope.launch {
                    delay(ERROR_DISMISS_DELAY_MS)
                    if (boundSeq == attemptSeq) {
                        CardDispatchCoordinator.clearSilentLoginState()
                        stopSelf()
                    }
                }
            }
        }
    }

    private fun executeOfficialSuccessSideEffects(
        officialAttempt: LoginAttempt,
        officialResult: LoginResult.Success,
        serviceAttempt: AttemptSnapshot,
        boundSeq: Long,
        portalUrl: String,
        successEvidence: LastCardSuccessEvidence,
        inspectorSucceeded: Boolean
    ) {
        val officialBalance = officialResult.balanceText.orEmpty()
        val officialTimeLeft = officialResult.timeLeftText.orEmpty()
        val hasBalanceInfo = officialBalance.isNotBlank() || officialTimeLeft.isNotBlank()
        val effectiveStatusDetails = officialResult.statusDetails.orEmpty().ifBlank {
            if (!hasBalanceInfo) BALANCE_NOT_AVAILABLE_AR else ""
        }
        val successTitle = if (hasBalanceInfo) {
            "✅ تم الاتصال بالشبكة"
        } else {
            "✅ تم الاتصال بالشبكة بنجاح"
        }
        val fixedCode = serviceAttempt.fixedCardCode
        val initialSsid = serviceAttempt.latestResolvedSsid
            .ifBlank { serviceAttempt.fixedSsid }
            .ifBlank { officialResult.ssid }
        val app = KartiApplication.fromOrNull(applicationContext)

        if (boundSeq == attemptSeq) {
            CardDispatchCoordinator.updateSilentLoginState(
                SilentLoginState.Success(
                    code = fixedCode,
                    networkName = initialSsid,
                    balanceText = officialBalance,
                    timeLeftText = officialTimeLeft,
                    statusDetails = effectiveStatusDetails
                )
            )
            stopService(Intent(this, OverlayBubbleService::class.java))
            startSilentForeground(successTitle)
        }

        saveAndFinalizeJob?.cancel()
        saveAndFinalizeJob = lifecycleScope.launch {
            val hasStrongEvidence = officialResult.evidences.any {
                it in LoginAttemptManager.STRONG_SUCCESS_EVIDENCES
            }
            val canAttemptSave = officialAttempt.submitClicked &&
                officialAttempt.submittedAt != null &&
                !officialAttempt.alreadyAuthenticated &&
                hasStrongEvidence &&
                fixedCode.isNotBlank()

            val saveOutcomeResult: Result<SaveLastCardOutcome> = if (canAttemptSave) {
                runCatching {
                    commitLastCardForConfirmedAttemptAsync(
                        context = applicationContext,
                        attempt = serviceAttempt,
                        portalUrl = portalUrl,
                        successEvidence = successEvidence
                    )
                }
            } else {
                Result.success(
                    SaveLastCardOutcome(
                        status = LastCardSaveResultStatus.SKIPPED,
                        providerKey = serviceAttempt.fixedProviderKey,
                        ssid = initialSsid,
                        skipReason = "preconditions_not_met",
                        rejectedReason = when {
                            fixedCode.isBlank() -> LastCardSaveRejectedReason.NO_CARD_CODE
                            !officialAttempt.submitClicked ||
                                officialAttempt.submittedAt == null ||
                                officialAttempt.alreadyAuthenticated ->
                                LastCardSaveRejectedReason.ALREADY_AUTHENTICATED_WITHOUT_SUBMIT
                            else -> LastCardSaveRejectedReason.NO_SUCCESS_EVIDENCE
                        }
                    )
                )
            }

            val saveOutcome = saveOutcomeResult.getOrNull()
            val saveStatusLabel = when {
                saveOutcomeResult.isFailure -> "FAILED"
                saveOutcome != null -> saveOutcome.status.name
                else -> "FAILED"
            }
            val saveReasonLabel = when {
                saveOutcomeResult.isFailure ->
                    saveOutcomeResult.exceptionOrNull()?.javaClass?.simpleName ?: "commit_exception"
                saveOutcome != null ->
                    saveOutcome.skipReason ?: saveOutcome.rejectedReason.name.takeIf { it != "NONE" }
                else -> "commit_failed"
            }

            SilentLoginAttemptShadowBridge.onLastCardSaveOutcome(
                context = applicationContext,
                attemptId = officialAttempt.attemptId,
                outcomeStatus = saveStatusLabel,
                reason = saveReasonLabel,
                portalUrlOrHost = portalUrl,
                cardCodeToRedact = fixedCode
            )

            val confirmedSsid = saveOutcome?.ssid.orEmpty()
                .ifBlank { initialSsid }
            val confirmedProviderKey = saveOutcome?.providerKey.orEmpty()
                .ifBlank { serviceAttempt.fixedProviderKey }
                .ifBlank { officialResult.providerKey }
            if (boundSeq == attemptSeq && confirmedSsid.isNotBlank()) {
                activeNetworkName = confirmedSsid
            }

            app?.silentLoginShadowDiagnosticStore?.recordBalanceObservation(
                balanceText = officialBalance,
                timeLeftText = officialTimeLeft,
                loginMode = com.example.session.LoginMode.SILENT.name,
                attemptId = officialAttempt.attemptId,
                sessionId = serviceAttempt.fixedSessionId.ifBlank { officialAttempt.sessionId },
                ssid = confirmedSsid,
                providerKey = confirmedProviderKey,
                portalHost = portalUrl,
                cardCodeToRedact = fixedCode,
                notAvailableReason = if (!inspectorSucceeded) {
                    SilentLoginShadowDiagnosticStore.REASON_BALANCE_TIMEOUT_OR_PARSE_FAILURE
                } else {
                    SilentLoginShadowDiagnosticStore.REASON_PAGE_LACKS_BALANCE_FIELDS
                }
            )

            if (saveOutcome?.saved == true && confirmedSsid.isNotBlank()) {
                CardDispatchCoordinator.markPortalLoginSuccess(
                    context = applicationContext,
                    code = fixedCode,
                    confirmedNetworkName = confirmedSsid
                )
            } else {
                CardDispatchCoordinator.clearPendingCode()
            }

            if (boundSeq == attemptSeq) {
                CardDispatchCoordinator.updateSilentLoginState(
                    SilentLoginState.Success(
                        code = fixedCode,
                        networkName = confirmedSsid,
                        balanceText = officialBalance,
                        timeLeftText = officialTimeLeft,
                        statusDetails = effectiveStatusDetails
                    )
                )
            }

            // Never persist fake, stale, or blank balance when the portal didn't expose one.
            if (hasBalanceInfo) {
                app?.settingsDataStore?.saveLastBalanceInfo(
                    balanceText = officialBalance,
                    timeLeftText = officialTimeLeft,
                    networkName = confirmedSsid,
                    cardCode = fixedCode
                )
            }

            PortalSuccessNotificationHelper.postSuccessNotification(
                context = this@SilentPortalLoginService,
                title = successTitle,
                balanceText = officialBalance,
                timeLeftText = officialTimeLeft,
                networkName = confirmedSsid,
                cardCode = fixedCode,
                source = PortalSuccessNotificationHelper.NotificationSource.SILENT
            )

            val vibrate = app?.settingsDataStore?.settingsFlow?.first()?.vibrationEnabled ?: true
            if (vibrate) {
                PermissionHelper.triggerSuccessVibration(this@SilentPortalLoginService)
            }
            if (!PermissionHelper.isOverlayGranted(this@SilentPortalLoginService)) {
                val toastMsg = buildString {
                    append(successTitle)
                    if (officialBalance.isNotBlank()) {
                        append("\n📦 رصيدك الحالي: ")
                        append(officialBalance)
                    }
                    if (officialTimeLeft.isNotBlank()) {
                        append("\n⏳ الصلاحية المتبقية: ")
                        append(officialTimeLeft)
                    }
                    if (!hasBalanceInfo) {
                        append('\n')
                        append(BALANCE_NOT_AVAILABLE_AR)
                    }
                }
                Toast.makeText(
                    this@SilentPortalLoginService,
                    toastMsg,
                    Toast.LENGTH_LONG
                ).show()
            }

            SilentLoginAttemptShadowBridge.onSideEffectsExecuted(
                context = applicationContext,
                attemptId = officialAttempt.attemptId
            )

            autoFinishJob?.cancel()
            autoFinishJob = launch {
                delay(SUCCESS_DISMISS_DELAY_MS)
                if (boundSeq == attemptSeq) {
                    CardDispatchCoordinator.clearSilentLoginState()
                    stopSelf()
                }
            }
        }
    }

    private fun executeOfficialAlreadyAuthenticatedSideEffects(
        officialAttempt: LoginAttempt,
        officialResult: LoginResult.AlreadyAuthenticated,
        serviceAttempt: AttemptSnapshot,
        boundSeq: Long,
        portalUrl: String,
        check: AlreadyAuthenticatedCheckResult?,
        inspectorSucceeded: Boolean
    ) {
        val fixedCode = serviceAttempt.fixedCardCode
        val resolvedIdentity = LastCardByProviderStore.resolveLastCardIdentity(
            context = applicationContext,
            serviceAttempt.latestResolvedSsid.ifBlank { serviceAttempt.fixedSsid },
            allowDetectedCoordinatorFallback = true,
            allowAttemptCandidatesWhenDisconnected = false,
            portalUrlHint = portalUrl
        )
        val resolvedSsid = resolvedIdentity.ssid
            .ifBlank { serviceAttempt.latestResolvedSsid.ifBlank { serviceAttempt.fixedSsid } }
            .ifBlank { officialResult.ssid }
        val resolvedProvider = resolvedIdentity.providerKey
            .ifBlank { serviceAttempt.fixedProviderKey }
            .ifBlank { officialResult.providerKey }
        val resolvedHostEvidence = resolvedIdentity.portalHostEvidence.ifBlank {
            NetworkIdentityNormalizer.extractPortalHostForEvidence(portalUrl)
        }
        if (boundSeq == attemptSeq && resolvedSsid.isNotBlank()) {
            activeNetworkName = resolvedSsid
        }

        val officialBalance = officialResult.balanceText.orEmpty()
        val officialTimeLeft = officialResult.timeLeftText.orEmpty()
        val officialDetails = officialResult.statusDetails.orEmpty()
        val hasBalanceInfo = officialBalance.isNotBlank() || officialTimeLeft.isNotBlank()
        val successTitle = "✅ أنت مسجل دخول بالفعل على هذه الشبكة"

        // Strict no-save rule: never save Last Card or call markPortalLoginSuccess when submit did not occur.
        CardDispatchCoordinator.clearPendingCode()

        LastCardDiagnosticStore.getInstance(applicationContext).recordSaveSkippedAlreadyAuthenticatedNoSubmit(
            ssid = resolvedSsid,
            providerKey = resolvedProvider,
            identitySource = if (resolvedIdentity.source != LastCardIdentitySource.NONE) {
                resolvedIdentity.source
            } else {
                serviceAttempt.identitySource
            },
            storedKey = resolvedProvider.takeIf { it.isNotBlank() }
                ?.let { LastCardByProviderStore.codeKey(it) }.orEmpty(),
            maskedCode = LastCardByProviderStore.maskCardCode(fixedCode),
            networkSessionProviderKey = resolvedIdentity.networkSessionProviderKey,
            portalHostEvidence = resolvedHostEvidence
        )
        SilentLoginAttemptShadowBridge.onLastCardSaveOutcome(
            context = applicationContext,
            attemptId = officialAttempt.attemptId,
            outcomeStatus = "SKIPPED",
            reason = LastCardByProviderStore.SKIP_REASON_ALREADY_AUTHENTICATED_NO_SUBMIT,
            portalUrlOrHost = portalUrl,
            cardCodeToRedact = fixedCode
        )

        val app = KartiApplication.fromOrNull(applicationContext)
        if (boundSeq == attemptSeq) {
            CardDispatchCoordinator.updateSilentLoginState(
                SilentLoginState.Success(
                    code = "",
                    networkName = resolvedSsid,
                    balanceText = officialBalance,
                    timeLeftText = officialTimeLeft,
                    statusDetails = officialDetails,
                    alreadyAuthenticated = true
                )
            )
            stopService(Intent(this, OverlayBubbleService::class.java))
            startSilentForeground(
                if (hasBalanceInfo) {
                    "الجلسة نشطة — الرصيد: ${officialBalance.ifBlank { officialTimeLeft }}"
                } else {
                    "تم العثور على جلسة نشطة، لم يتم إدخال كرت جديد"
                }
            )
        }

        saveAndFinalizeJob?.cancel()
        saveAndFinalizeJob = lifecycleScope.launch {
            val hasStatusOrLogout = (check?.hasStatusPage == true) ||
                (check?.hasLogoutControl == true) ||
                officialResult.evidences.any {
                    it == LoginVerificationEvidence.ALREADY_AUTHENTICATED_STATUS_PAGE ||
                        it == LoginVerificationEvidence.ALREADY_AUTHENTICATED_LOGOUT_CONTROL
                }
            if (hasBalanceInfo || hasStatusOrLogout) {
                app?.silentLoginShadowDiagnosticStore?.recordBalanceObservation(
                    balanceText = officialBalance,
                    timeLeftText = officialTimeLeft,
                    loginMode = com.example.session.LoginMode.SILENT.name,
                    attemptId = officialAttempt.attemptId,
                    sessionId = serviceAttempt.fixedSessionId.ifBlank { resolvedIdentity.sessionId.ifBlank { officialAttempt.sessionId } },
                    ssid = resolvedSsid,
                    providerKey = resolvedProvider,
                    portalHost = portalUrl,
                    cardCodeToRedact = fixedCode,
                    notAvailableReason = if (!inspectorSucceeded) {
                        SilentLoginShadowDiagnosticStore.REASON_BALANCE_TIMEOUT_OR_PARSE_FAILURE
                    } else {
                        SilentLoginShadowDiagnosticStore.REASON_PAGE_LACKS_BALANCE_FIELDS
                    }
                )
            }

            if (hasBalanceInfo) {
                app?.settingsDataStore?.saveLastBalanceInfo(
                    balanceText = officialBalance,
                    timeLeftText = officialTimeLeft,
                    networkName = resolvedSsid,
                    cardCode = ""
                )
            }

            PortalSuccessNotificationHelper.postSuccessNotification(
                context = this@SilentPortalLoginService,
                title = successTitle,
                balanceText = officialBalance,
                timeLeftText = officialTimeLeft,
                networkName = resolvedSsid,
                cardCode = "",
                source = PortalSuccessNotificationHelper.NotificationSource.SILENT,
                alreadyAuthenticated = true
            )

            val vibrate = app?.settingsDataStore?.settingsFlow?.first()?.vibrationEnabled ?: true
            if (vibrate) {
                PermissionHelper.triggerSuccessVibration(this@SilentPortalLoginService)
            }
            if (!PermissionHelper.isOverlayGranted(this@SilentPortalLoginService)) {
                val toastMsg = buildString {
                    append(successTitle)
                    append("\nتم العثور على جلسة نشطة، لم يتم إدخال كرت جديد")
                    if (officialBalance.isNotBlank()) {
                        append("\n📦 رصيدك الحالي: ")
                        append(officialBalance)
                    }
                    if (officialTimeLeft.isNotBlank()) {
                        append("\n⏳ الصلاحية المتبقية: ")
                        append(officialTimeLeft)
                    }
                }
                Toast.makeText(
                    this@SilentPortalLoginService,
                    toastMsg,
                    Toast.LENGTH_LONG
                ).show()
            }

            SilentLoginAttemptShadowBridge.onSideEffectsExecuted(
                context = applicationContext,
                attemptId = officialAttempt.attemptId
            )

            autoFinishJob?.cancel()
            autoFinishJob = launch {
                delay(SUCCESS_DISMISS_DELAY_MS)
                if (boundSeq == attemptSeq) {
                    CardDispatchCoordinator.clearSilentLoginState()
                    stopSelf()
                }
            }
        }
    }

    private fun executeOfficialFailureSideEffects(
        officialAttempt: LoginAttempt,
        officialResult: LoginResult.Failure,
        serviceAttempt: AttemptSnapshot?,
        boundSeq: Long,
        portalUrl: String,
        lastCardRejectedReason: LastCardSaveRejectedReason?
    ) {
        val fixedCode = serviceAttempt?.fixedCardCode?.ifBlank { activeCode } ?: activeCode
        if (lastCardRejectedReason != null && serviceAttempt != null) {
            LastCardDiagnosticStore.getInstance(applicationContext).recordSaveRejected(
                ssid = serviceAttempt.fixedSsid,
                providerKey = serviceAttempt.fixedProviderKey,
                identitySource = serviceAttempt.identitySource,
                storedKey = serviceAttempt.fixedProviderKey
                    .takeIf { it.isNotBlank() }
                    ?.let { LastCardByProviderStore.codeKey(it) }
                    .orEmpty(),
                maskedCode = LastCardByProviderStore.maskCardCode(fixedCode),
                rejectedReason = lastCardRejectedReason,
                portalHostEvidence = NetworkIdentityNormalizer.extractPortalHostForEvidence(
                    portalUrl.ifBlank { serviceAttempt.portalHostEvidence }
                ),
                reason = lastCardRejectedReason.name
            )
        }

        SilentLoginAttemptShadowBridge.onLastCardSaveOutcome(
            context = applicationContext,
            attemptId = officialAttempt.attemptId,
            outcomeStatus = "SKIPPED",
            reason = officialResult.reason.name,
            portalUrlOrHost = portalUrl,
            cardCodeToRedact = fixedCode
        )

        if (fixedCode.isNotBlank() && officialResult.reason in COPY_ON_FAILURE_REASONS) {
            CardDispatchCoordinator.copyToClipboard(
                this@SilentPortalLoginService,
                fixedCode,
                showToast = false
            )
        }

        if (boundSeq == attemptSeq) {
            CardDispatchCoordinator.updateSilentLoginState(
                SilentLoginState.Error(code = fixedCode, message = officialResult.userMessage)
            )
            startSilentForeground(officialResult.userMessage)
        }

        if (!PermissionHelper.isOverlayGranted(this)) {
            Toast.makeText(this, officialResult.userMessage, Toast.LENGTH_LONG).show()
        }

        SilentLoginAttemptShadowBridge.onSideEffectsExecuted(
            context = applicationContext,
            attemptId = officialAttempt.attemptId
        )

        autoFinishJob?.cancel()
        autoFinishJob = lifecycleScope.launch {
            delay(ERROR_DISMISS_DELAY_MS)
            if (boundSeq == attemptSeq) {
                CardDispatchCoordinator.clearSilentLoginState()
                stopSelf()
            }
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
        if (!isTerminalState) {
            SilentLoginAttemptShadowBridge.onCancelledObserved(
                context = applicationContext,
                handle = currentShadowHandle,
                currentServiceAttemptSeq = attemptSeq,
                cancelReason = "service_destroyed"
            )
        }
        sessionObserverJob?.cancel()
        timeoutJob?.cancel()
        reloadFlowJob?.cancel()
        retryInjectJob?.cancel()
        saveAndFinalizeJob?.cancel()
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
        internal const val RESULT_NOTIFICATION_ID = 4004
        private const val POST_SUBMIT_WAIT_MS = 3_000L
        private const val POST_RELOAD_SETTLE_MS = 250L
        private const val RELOAD_WAIT_TIMEOUT_MS = 6_000L
        private const val LOGIN_TIMEOUT_MS = 25_000L
        private const val SUCCESS_DISMISS_DELAY_MS = 6_000L
        private const val ERROR_DISMISS_DELAY_MS = 6_000L
        internal const val BALANCE_NOT_AVAILABLE_AR = "الرصيد غير متاح لهذه الجلسة"
        private val COPY_ON_FAILURE_REASONS = setOf(
            LoginFailureReason.SUBMIT_BUTTON_NOT_FOUND,
            LoginFailureReason.FORM_NOT_FOUND,
            LoginFailureReason.PORTAL_UNREACHABLE,
            LoginFailureReason.TIMEOUT,
            LoginFailureReason.UNVERIFIED_AFTER_SUBMIT
        )

        internal fun freezeAttemptSnapshot(
            context: android.content.Context,
            attemptId: Long,
            cardCode: String,
            fallbackSsid: String = ""
        ): AttemptSnapshot {
            val identity = LastCardByProviderStore.resolveLastCardIdentity(
                context = context.applicationContext,
                fallbackSsid,
                allowDetectedCoordinatorFallback = true,
                allowAttemptCandidatesWhenDisconnected = true
            )
            val trustedSsid = LastCardByProviderStore.cleanRawSsid(identity.ssid)
            val trustedProvider = if (trustedSsid.isNotBlank()) {
                identity.providerKey
            } else {
                ""
            }
            return AttemptSnapshot(
                attemptId = attemptId,
                fixedCardCode = cardCode.trim(),
                fixedSsid = trustedSsid,
                fixedProviderKey = trustedProvider,
                fixedSessionId = identity.sessionId,
                identitySource = if (trustedSsid.isNotBlank()) identity.source else LastCardIdentitySource.NONE,
                portalHostEvidence = identity.portalHostEvidence,
                latestResolvedSsid = trustedSsid
            )
        }

        internal suspend fun commitLastCardForConfirmedAttemptAsync(
            context: android.content.Context,
            attempt: AttemptSnapshot,
            portalUrl: String = "",
            successEvidence: LastCardSuccessEvidence = LastCardSuccessEvidence.UNKNOWN,
            waitForSessionTimeoutMs: Long = LastCardByProviderStore.DEFAULT_SAVE_SESSION_WAIT_MS,
            pollIntervalMs: Long = LastCardByProviderStore.DEFAULT_SAVE_SESSION_POLL_MS,
            liveWifiSsidProvider: (android.content.Context) -> String = LastCardByProviderStore::resolveCurrentWifiSsid
        ): SaveLastCardOutcome {
            val appContext = context.applicationContext
            val resolution = LastCardByProviderStore.resolveNetworkIdentityForSave(
                context = appContext,
                attemptFixedSsid = attempt.fixedSsid,
                attemptLatestResolvedSsid = attempt.latestResolvedSsid,
                portalUrlHint = portalUrl,
                waitForSessionTimeoutMs = waitForSessionTimeoutMs,
                pollIntervalMs = pollIntervalMs,
                liveWifiSsidProvider = liveWifiSsidProvider
            )
            val hostEvidence = resolution.portalHostEvidence.ifBlank { attempt.portalHostEvidence }
            return LastCardByProviderStore.saveSuccessfulCardForAttempt(
                context = appContext,
                fixedSsid = resolution.ssid,
                fixedProviderKey = resolution.providerKey,
                cardCode = attempt.fixedCardCode,
                identitySource = resolution.source,
                sessionId = attempt.fixedSessionId.ifBlank { resolution.sessionId },
                attemptId = "silent_${attempt.attemptId}",
                portalHostEvidence = hostEvidence,
                portalUrlEvidence = portalUrl,
                successEvidence = successEvidence
            )
        }

        internal fun commitLastCardForConfirmedAttempt(
            context: android.content.Context,
            attempt: AttemptSnapshot,
            portalUrl: String = "",
            successEvidence: LastCardSuccessEvidence = LastCardSuccessEvidence.UNKNOWN
        ): SaveLastCardOutcome {
            return kotlinx.coroutines.runBlocking {
                commitLastCardForConfirmedAttemptAsync(
                    context = context,
                    attempt = attempt,
                    portalUrl = portalUrl,
                    successEvidence = successEvidence,
                    waitForSessionTimeoutMs = 0L
                )
            }
        }

        internal data class AlreadyAuthenticatedCheckResult(
            val isAlreadyAuthenticated: Boolean,
            val pageUrl: String = "",
            val balanceText: String = "",
            val timeLeftText: String = "",
            val statusDetails: String = "",
            val hasStatusPage: Boolean = false,
            val hasLogoutControl: Boolean = false,
            val hasBalanceData: Boolean = false,
            val isValidatedWifiSession: Boolean = false,
            val internetCheckPassed: Boolean? = null,
            val hasBlockingPortalError: Boolean = false,
            val hasVisibleLoginForm: Boolean = false,
            val jsInspectorFailed: Boolean = false
        ) {
            val evidences: Set<LoginVerificationEvidence>
                get() = buildSet {
                    if (hasStatusPage) add(LoginVerificationEvidence.ALREADY_AUTHENTICATED_STATUS_PAGE)
                    if (hasLogoutControl) add(LoginVerificationEvidence.ALREADY_AUTHENTICATED_LOGOUT_CONTROL)
                    if (hasBalanceData) add(LoginVerificationEvidence.ALREADY_AUTHENTICATED_BALANCE_FOUND)
                    if (isValidatedWifiSession) add(LoginVerificationEvidence.ALREADY_AUTHENTICATED_NETWORK_VALIDATED)
                    if (internetCheckPassed == true && isNotEmpty()) {
                        add(LoginVerificationEvidence.ALREADY_AUTHENTICATED_INTERNET_ACCESS)
                    }
                }
        }

        private val REAL_PORTAL_REJECTION_PHRASES = listOf(
            "غير صحيح",
            "خاطئ",
            "خطأ",
            "غير صالح",
            "غير موجود",
            "منتهي",
            "منتهية",
            "انتهى",
            "انتهت",
            "انتهى الرصيد",
            "انتهى الوقت",
            "نفاد",
            "نفذ",
            "نفذت",
            "مستنفد",
            "استنفذ",
            "لا يوجد رصيد",
            "رصيدك نفذ",
            "رصيدك غير كافي",
            "رصيدك لا يكفي",
            "رصيدك منتهي",
            "مستخدم حاليا",
            "مستخدم حالياً",
            "تم استخدام",
            "جهاز آخر",
            "جهاز اخر",
            "محظور",
            "موقوف",
            "معطل",
            "مرفوض",
            "فشل",
            "فشل تسجيل الدخول",
            "invalid",
            "expired",
            "wrong",
            "not found",
            "already in use",
            "another device",
            "simultaneous",
            "no credit",
            "out of credit",
            "insufficient credit",
            "limit reached",
            "uptime limit",
            "traffic limit",
            "session limit",
            "disabled",
            "denied",
            "blocked",
            "failed",
            "incorrect"
        )

        private val ACTIVE_SESSION_POSITIVE_PHRASES = listOf(
            "already logged",
            "already connected",
            "logged in",
            "you are logged in",
            "active session",
            "تم تسجيل الدخول",
            "مسجل دخول",
            "متصل بالفعل",
            "جلسة نشطة",
            "أنت متصل"
        )

        private val VISIBLE_LOGIN_PROMPT_PHRASES = listOf(
            "ادخل رقم الكرت",
            "أدخل رقم الكرت",
            "ادخل رمز الدخول",
            "أدخل رمز الدخول",
            "enter card number",
            "enter voucher",
            "voucher code"
        )

        internal fun evaluateAlreadyAuthenticatedState(
            wasActuallySubmitted: Boolean,
            snap: JSONObject?,
            bodySnippet: String = "",
            fallbackPageUrl: String = "",
            realInternetConfirmed: Boolean? = null,
            isValidatedWifiSameNetwork: Boolean = false,
            submittedAtMs: Long? = null
        ): AlreadyAuthenticatedCheckResult {
            val pageUrl = snap?.optString("url", fallbackPageUrl).orEmpty().ifBlank { fallbackPageUrl }
            if (snap == null || snap.optBoolean("jsError", false)) {
                return AlreadyAuthenticatedCheckResult(
                    isAlreadyAuthenticated = false,
                    pageUrl = pageUrl,
                    internetCheckPassed = realInternetConfirmed,
                    jsInspectorFailed = true
                )
            }

            if (wasActuallySubmitted || submittedAtMs != null) {
                return AlreadyAuthenticatedCheckResult(
                    isAlreadyAuthenticated = false,
                    pageUrl = pageUrl,
                    internetCheckPassed = realInternetConfirmed
                )
            }

            val hasLogoutControl = snap.optBoolean("hasLogoutButton", false)
            val loginInputVisible = snap.optBoolean("hasLoginInput", false)
            val loginButtonVisible = snap.optBoolean("hasLoginButton", false)
            val loginPromptFromSnap = snap.optBoolean("hasLoginPrompt", false)
            val loginFormVisibleFlag = snap.optBoolean("hasVisibleLoginForm", false)
            val bodyLower = bodySnippet.lowercase(Locale.ROOT)
            val loginPromptInBody = !hasLogoutControl &&
                VISIBLE_LOGIN_PROMPT_PHRASES.any { bodyLower.contains(it.lowercase(Locale.ROOT)) }

            // Priority 1: Any visible login UI element overrides internet probe, URL, old balance, or hidden DOM nodes
            val hasVisibleLoginForm = loginInputVisible ||
                loginButtonVisible ||
                loginPromptFromSnap ||
                loginFormVisibleFlag ||
                loginPromptInBody

            if (hasVisibleLoginForm) {
                return AlreadyAuthenticatedCheckResult(
                    isAlreadyAuthenticated = false,
                    pageUrl = pageUrl,
                    internetCheckPassed = realInternetConfirmed,
                    hasVisibleLoginForm = true
                )
            }

            val hasBalanceKeywords = snap.optBoolean("hasBalanceKeywords", false)
            val jsHasErrorKeywords = snap.optBoolean("hasErrorKeywords", false)
            val errorMessage = snap.optString("errorMessage", "").trim()
            val alertMessage = snap.optString("alertMessage", "").trim()
            val statusDetails = snap.optString("statusDetails", "").trim()
            val balanceText = WifiPortalHelper.formatExtractedBalance(
                snap.optString("remainingBalanceRaw", "").trim()
            )
            val timeLeftText = WifiPortalHelper.formatExtractedTimeLeft(
                snap.optString("remainingTimeRaw", "").trim()
            )
            val isKnownStatusUrl = WifiPortalHelper.isBalanceOrStatusUrl(pageUrl)

            val combinedLower = listOf(errorMessage, alertMessage, bodySnippet)
                .joinToString(" ")
                .lowercase(Locale.ROOT)
            val errorMessageLower = errorMessage.lowercase(Locale.ROOT)
            val hasExplicitRejectionPhrase = REAL_PORTAL_REJECTION_PHRASES.any { combinedLower.contains(it) }
            val hasActiveSessionPhrase = ACTIVE_SESSION_POSITIVE_PHRASES.any { combinedLower.contains(it) }
            val errorMessageIsActiveSessionOnly = errorMessage.isNotBlank() &&
                ACTIVE_SESSION_POSITIVE_PHRASES.any { errorMessageLower.contains(it) } &&
                !REAL_PORTAL_REJECTION_PHRASES.any { errorMessageLower.contains(it) }

            // Priority 2: Explicit portal error overrides internet probe or validated network flags
            val hasBlockingError = alertMessage.isNotBlank() ||
                hasExplicitRejectionPhrase ||
                (errorMessage.isNotBlank() && !errorMessageIsActiveSessionOnly) ||
                (jsHasErrorKeywords && !hasLogoutControl &&
                    balanceText.isBlank() && timeLeftText.isBlank() &&
                    !hasActiveSessionPhrase)

            if (hasBlockingError) {
                return AlreadyAuthenticatedCheckResult(
                    isAlreadyAuthenticated = false,
                    pageUrl = pageUrl,
                    internetCheckPassed = realInternetConfirmed,
                    hasBlockingPortalError = true
                )
            }

            // Priority 3: Confirmed active session requires >= 1 strong evidence (never URL/c.net or probe alone)
            val hasBalanceData = balanceText.isNotBlank() || timeLeftText.isNotBlank()
            val hasStatusPage = hasActiveSessionPhrase ||
                statusDetails.isNotBlank() ||
                (hasBalanceKeywords && (hasLogoutControl || hasBalanceData || isKnownStatusUrl)) ||
                (isKnownStatusUrl && (hasLogoutControl || hasBalanceData || hasActiveSessionPhrase || hasBalanceKeywords || statusDetails.isNotBlank()))

            val temp = AlreadyAuthenticatedCheckResult(
                isAlreadyAuthenticated = false,
                pageUrl = pageUrl,
                balanceText = balanceText,
                timeLeftText = timeLeftText,
                statusDetails = statusDetails,
                hasStatusPage = hasStatusPage,
                hasLogoutControl = hasLogoutControl,
                hasBalanceData = hasBalanceData,
                isValidatedWifiSession = isValidatedWifiSameNetwork,
                internetCheckPassed = realInternetConfirmed,
                hasBlockingPortalError = false,
                hasVisibleLoginForm = false,
                jsInspectorFailed = false
            )
            val hasAnyStrongEvidence = hasLogoutControl || hasStatusPage || hasBalanceData || isValidatedWifiSameNetwork
            return temp.copy(isAlreadyAuthenticated = hasAnyStrongEvidence)
        }
    }
}

internal object PortalSuccessNotificationHelper {

    enum class NotificationSource {
        SILENT,
        PREVIEW
    }

    private const val NOTIFICATION_DEDUPE_WINDOW_MS = 15_000L
    private val lock = Any()

    @Volatile
    private var lastPostedFingerprint: String = ""

    @Volatile
    private var lastPostedAtMs: Long = 0L

    @Volatile
    private var lastPostedSource: NotificationSource? = null

    fun resetForTesting() {
        synchronized(lock) {
            lastPostedFingerprint = ""
            lastPostedAtMs = 0L
            lastPostedSource = null
        }
    }

    fun buildSuccessNotification(
        context: android.content.Context,
        title: String,
        balanceText: String,
        timeLeftText: String,
        networkName: String,
        cardCode: String,
        alreadyAuthenticated: Boolean = false
    ): Notification {
        val appContext = context.applicationContext
        val cleanCode = cardCode.trim()
        val cleanNet = LastCardByProviderStore.cleanRawSsid(networkName)
        val openAppIntent = PendingIntent.getActivity(
            appContext,
            215,
            Intent(appContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val summaryLine = when {
            balanceText.isNotBlank() -> "📦 رصيدك الحالي: $balanceText"
            timeLeftText.isNotBlank() -> "⏳ الصلاحية المتبقية: $timeLeftText"
            alreadyAuthenticated -> "تم العثور على جلسة نشطة، لم يتم إدخال كرت جديد"
            else -> "الرصيد غير متاح لهذه الجلسة"
        }

        val expandedBody = buildString {
            if (alreadyAuthenticated) {
                append("تم العثور على جلسة نشطة، لم يتم إدخال كرت جديد")
            }
            if (balanceText.isNotBlank()) {
                if (isNotEmpty()) append('\n')
                append("📦 رصيدك الحالي: ")
                append(balanceText)
            }
            if (timeLeftText.isNotBlank()) {
                if (isNotEmpty()) append('\n')
                append("⏳ الصلاحية المتبقية: ")
                append(timeLeftText)
            }
            if (!alreadyAuthenticated && balanceText.isBlank() && timeLeftText.isBlank()) {
                append("الرصيد غير متاح لهذه الجلسة")
            }
            if (cleanNet.isNotBlank()) {
                if (isNotEmpty()) append('\n')
                append("الشبكة: ")
                append(cleanNet)
            }
            if (isEmpty()) {
                if (cleanCode.isNotBlank()) {
                    append("تم تأكيد الاتصال بالإنترنت بالكود: ")
                    append(cleanCode)
                } else {
                    append("تم تسجيل الدخول وعرض تفاصيل الرصيد")
                }
            } else if (!alreadyAuthenticated && cleanCode.isNotBlank()) {
                append('\n')
                append("الكود: ")
                append(cleanCode)
            }
        }

        return NotificationCompat.Builder(appContext, KartiApplication.CHANNEL_PORTAL_ALERT)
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
    }

    fun postSuccessNotification(
        context: android.content.Context,
        title: String,
        balanceText: String,
        timeLeftText: String,
        networkName: String,
        cardCode: String,
        source: NotificationSource,
        alreadyAuthenticated: Boolean = false,
        timeProvider: () -> Long = { System.currentTimeMillis() },
        notificationPoster: ((android.content.Context, Int, Notification) -> Unit)? = null
    ): Boolean {
        val appContext = context.applicationContext
        val cleanBalance = balanceText.trim()
        val cleanTime = timeLeftText.trim()
        val cleanCode = cardCode.trim()
        val cleanNet = LastCardByProviderStore.cleanRawSsid(networkName)
        val fingerprint = listOf(
            cleanCode,
            cleanNet,
            cleanBalance,
            cleanTime,
            if (alreadyAuthenticated) "already_auth" else "submitted"
        ).joinToString("|")

        val now = timeProvider()
        val shouldSuppress = synchronized(lock) {
            val activeSilentState = CardDispatchCoordinator.silentLoginState.value
            val silentFlowBusyOrCompleted = activeSilentState is SilentLoginState.Connecting ||
                activeSilentState is SilentLoginState.Success
            if (source == NotificationSource.PREVIEW && silentFlowBusyOrCompleted) {
                true
            } else {
                val recent = (now - lastPostedAtMs) in 0L..NOTIFICATION_DEDUPE_WINDOW_MS
                val samePayload = lastPostedFingerprint == fingerprint
                val sameCardRecent = cleanCode.isNotBlank() &&
                    lastPostedFingerprint.startsWith("$cleanCode|") &&
                    recent
                if (recent && (samePayload || (source == NotificationSource.PREVIEW && lastPostedSource == NotificationSource.SILENT && sameCardRecent))) {
                    true
                } else {
                    lastPostedFingerprint = fingerprint
                    lastPostedAtMs = now
                    lastPostedSource = source
                    false
                }
            }
        }
        if (shouldSuppress) return false

        if (notificationPoster == null && !PermissionHelper.isNotificationGranted(appContext)) {
            return false
        }

        val notification = buildSuccessNotification(
            context = appContext,
            title = title,
            balanceText = cleanBalance,
            timeLeftText = cleanTime,
            networkName = cleanNet,
            cardCode = cleanCode,
            alreadyAuthenticated = alreadyAuthenticated
        )

        return if (notificationPoster != null) {
            runCatching {
                notificationPoster(appContext, 4004, notification)
                true
            }.getOrDefault(false)
        } else {
            val nm = appContext.getSystemService(NotificationManager::class.java) ?: return false
            runCatching {
                nm.notify(4004, notification)
                true
            }.getOrDefault(false)
        }
    }
}
