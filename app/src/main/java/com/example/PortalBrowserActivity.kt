package com.example

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Message
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.KartiSettings
import com.example.data.local.LastCardByProviderStore
import com.example.data.local.PortalSaveVerificationInput
import com.example.data.local.SaveLastCardOutcome
import com.example.ocr.OcrAnalyzer
import com.example.ocr.OcrScanState
import com.example.service.CardDispatchCoordinator
import com.example.service.OcrLiveStatusBanner
import com.example.service.OverlayBubbleService
import com.example.service.PortalSuccessNotificationHelper
import com.example.service.SilentLoginAttemptShadowBridge
import com.example.service.SilentPortalLoginService
import com.example.session.LoginMode
import com.example.session.LoginVerificationEvidence
import com.example.session.NetworkIdentityNormalizer
import com.example.session.diagnostics.LastCardDiagnosticStore
import com.example.session.diagnostics.LastCardIdentitySource
import com.example.session.diagnostics.LastCardSaveRejectedReason
import com.example.session.diagnostics.LastCardSuccessEvidence
import com.example.session.diagnostics.SilentLoginShadowDiagnosticStore
import com.example.ui.components.CameraScannerViewfinderBox
import com.example.ui.components.ScannedCodeReviewPanel
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.CyanSecondary
import com.example.ui.theme.DeepNavySurface
import com.example.ui.theme.ElevatedNavyCard
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.KartiTheme
import com.example.ui.theme.MidnightBg
import com.example.utils.PermissionHelper
import com.example.utils.WifiPortalHelper
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.URI
import java.util.Locale
import java.util.concurrent.Executors

class PortalBrowserActivity : ComponentActivity() {

    private var autoStartScannerState by mutableStateOf(true)
    private var prefillCodeState by mutableStateOf<String?>(null)
    private var networkNameState by mutableStateOf("")
    private var autoSubmitOnLockState by mutableStateOf(false)
    private var forceAutoClickState by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(DeepNavySurface.toArgb()),
            navigationBarStyle = SystemBarStyle.dark(DeepNavySurface.toArgb())
        )
        applyLaunchIntent(intent)
        WifiPortalHelper.bindToWifiNetwork(this)

        setContent {
            val app = applicationContext as KartiApplication
            val settings by app.settingsDataStore.settingsFlow.collectAsStateWithLifecycle(
                initialValue = KartiSettings()
            )
            KartiTheme {
                PortalBrowserScreen(
                    initialShowScanner = autoStartScannerState,
                    initialPrefillCode = prefillCodeState,
                    initialAutoSubmitOnLock = autoSubmitOnLockState,
                    initialForceAutoClick = forceAutoClickState,
                    networkName = networkNameState,
                    settings = settings,
                    onConsumeScannerTrigger = { autoStartScannerState = false },
                    onConsumePrefillCode = { prefillCodeState = null },
                    onClosePortal = { finish() }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyLaunchIntent(intent)
        WifiPortalHelper.bindToWifiNetwork(this)
    }

    override fun onStart() {
        super.onStart()
        CardDispatchCoordinator.setPortalBrowserOpen(true)
    }

    override fun onStop() {
        CardDispatchCoordinator.setPortalBrowserOpen(false)
        super.onStop()
    }

    override fun onDestroy() {
        CardDispatchCoordinator.setPortalBrowserOpen(false)
        WifiPortalHelper.unbindProcessNetwork(this)
        super.onDestroy()
    }

    private fun applyLaunchIntent(intent: Intent?) {
        autoStartScannerState = intent?.getBooleanExtra(EXTRA_AUTO_START_SCANNER, false) == true
        autoSubmitOnLockState = intent?.getBooleanExtra(EXTRA_AUTO_SUBMIT_ON_LOCK, false) == true
        forceAutoClickState = intent?.getBooleanExtra(EXTRA_FORCE_AUTO_CLICK, false) == true
        prefillCodeState = intent?.getStringExtra(EXTRA_PREFILL_CODE)?.takeIf { it.isNotBlank() }
        val extraNet = intent?.getStringExtra(EXTRA_NETWORK_NAME).orEmpty()
        networkNameState = extraNet.ifBlank { CardDispatchCoordinator.detectedNetworkName.value }
    }

    internal data class PreviewBalanceExtractionResult(
        val isConfirmedLoginSuccess: Boolean,
        val balanceText: String = "",
        val timeLeftText: String = "",
        val statusDetails: String = "",
        val hasBalanceData: Boolean = false,
        val failureReason: String = SilentLoginShadowDiagnosticStore.REASON_PAGE_LACKS_BALANCE_FIELDS,
        val lastCardDecision: com.example.data.local.PortalSaveVerificationDecision =
            com.example.data.local.PortalSaveVerificationDecision(shouldSave = false),
        val alreadyAuthenticated: Boolean = false,
        val evidences: Set<LoginVerificationEvidence> = emptySet(),
        val hasStatusPage: Boolean = false,
        val hasLogoutControl: Boolean = false,
        val internetCheckPassed: Boolean? = null
    )

    companion object {
        const val EXTRA_AUTO_START_SCANNER = "extra_auto_start_scanner"
        const val EXTRA_PREFILL_CODE = "extra_prefill_code"
        const val EXTRA_NETWORK_NAME = "extra_network_name"
        const val EXTRA_AUTO_SUBMIT_ON_LOCK = "extra_auto_submit_on_lock"
        const val EXTRA_FORCE_AUTO_CLICK = "extra_force_auto_click"

        private val BLOCKED_EXTERNAL_HOST_SUFFIXES = listOf(
            "gstatic.com",
            "google.com",
            "googleapis.com",
            "googleusercontent.com",
            "youtube.com",
            "youtu.be",
            "captive.apple.com",
            "apple.com",
            "facebook.com",
            "whatsapp.com",
            "instagram.com",
            "tiktok.com",
            "twitter.com",
            "x.com",
            "cloudflare.com"
        )

        internal fun isExternalNonPortalHost(hostOrUrl: String?): Boolean {
            val host = extractCleanHost(hostOrUrl)
            if (host.isBlank()) return true
            return BLOCKED_EXTERNAL_HOST_SUFFIXES.any { blocked ->
                host == blocked || host.endsWith(".$blocked")
            }
        }

        internal fun extractCleanHost(rawUrlOrHost: String?): String {
            val trimmed = rawUrlOrHost?.trim().orEmpty()
            if (trimmed.isBlank()) return ""
            val lower = trimmed.lowercase(Locale.ROOT)
            if (lower.startsWith("about:") ||
                lower.startsWith("javascript:") ||
                lower.startsWith("data:") ||
                lower.startsWith("file:")
            ) {
                return ""
            }
            val parsedHost = runCatching {
                val withScheme = if ("://" in trimmed) trimmed else "http://$trimmed"
                URI(withScheme).host.orEmpty()
            }.getOrDefault("")
            val fallbackHost = NetworkIdentityNormalizer.extractPortalHostForEvidence(trimmed)
            return parsedHost.ifBlank { fallbackHost }
                .substringBefore(':')
                .trim()
                .lowercase(Locale.ROOT)
        }

        internal fun isSafePortalHostForJs(
            targetUrl: String?,
            expectedPortalUrlOrHost: String? = null,
            startGatewayUrl: String? = null
        ): Boolean {
            val trimmedTarget = targetUrl?.trim().orEmpty()
            if (trimmedTarget.isBlank()) return false
            val lowerTarget = trimmedTarget.lowercase(Locale.ROOT)
            if (!lowerTarget.startsWith("http://") && !lowerTarget.startsWith("https://")) {
                return false
            }
            val targetHost = extractCleanHost(trimmedTarget)
            if (targetHost.isBlank() || isExternalNonPortalHost(targetHost)) {
                return false
            }

            val allowedHosts = listOfNotNull(
                extractCleanHost(expectedPortalUrlOrHost).takeIf {
                    it.isNotBlank() && !isExternalNonPortalHost(it)
                },
                extractCleanHost(startGatewayUrl).takeIf {
                    it.isNotBlank() && !isExternalNonPortalHost(it)
                }
            ).distinct()

            if (allowedHosts.isNotEmpty()) {
                return allowedHosts.any { it == targetHost }
            }
            return true
        }

        internal fun evaluatePreviewPortalObservation(
            pageUrl: String,
            initialLoginUrl: String?,
            wasCodeSubmitted: Boolean,
            inspectorJson: JSONObject?,
            bodySnippet: String = "",
            hasInternetCheckPassed: Boolean = false,
            isValidatedWifiSameNetwork: Boolean = false
        ): PreviewBalanceExtractionResult {
            val knownStatusUrl = WifiPortalHelper.isBalanceOrStatusUrl(pageUrl)
            if (inspectorJson == null || inspectorJson.optBoolean("jsError", false)) {
                val confirmedPostSubmitUrl = wasCodeSubmitted && knownStatusUrl
                return PreviewBalanceExtractionResult(
                    isConfirmedLoginSuccess = confirmedPostSubmitUrl,
                    hasBalanceData = false,
                    failureReason = SilentLoginShadowDiagnosticStore.REASON_BALANCE_TIMEOUT_OR_PARSE_FAILURE,
                    alreadyAuthenticated = false,
                    evidences = emptySet(),
                    hasStatusPage = confirmedPostSubmitUrl,
                    hasLogoutControl = false,
                    internetCheckPassed = if (hasInternetCheckPassed) true else null
                )
            }

            val hasLoginInput = inspectorJson.optBoolean("hasLoginInput", true)
            val hasLogoutButton = inspectorJson.optBoolean("hasLogoutButton", false)
            val hasLoginButton = inspectorJson.optBoolean("hasLoginButton", false)
            val hasLoginPrompt = inspectorJson.optBoolean("hasLoginPrompt", false)
            val hasVisibleLoginForm = inspectorJson.optBoolean("hasVisibleLoginForm", false) ||
                hasLoginInput ||
                hasLoginButton ||
                (!hasLogoutButton && hasLoginPrompt)
            val hasBalanceKeywords = inspectorJson.optBoolean("hasBalanceKeywords", false)
            val hasErrorKeywords = inspectorJson.optBoolean("hasErrorKeywords", false)
            val extractedError = inspectorJson.optString("errorMessage", "").trim()
            val alertMsg = inspectorJson.optString("alertMessage", "").trim()
            val statusDetails = inspectorJson.optString("statusDetails", "").trim()
            val balanceText = WifiPortalHelper.formatExtractedBalance(
                inspectorJson.optString("remainingBalanceRaw", "").trim()
            )
            val timeLeftText = WifiPortalHelper.formatExtractedTimeLeft(
                inspectorJson.optString("remainingTimeRaw", "").trim()
            )

            val lastCardInput = PortalSaveVerificationInput(
                wasActuallySubmitted = wasCodeSubmitted,
                pageUrl = pageUrl,
                hasLoginInput = hasVisibleLoginForm,
                bodyText = bodySnippet,
                hasErrorKeywords = hasErrorKeywords,
                errorMessage = extractedError,
                alertMessage = alertMsg,
                hasLogoutControl = hasLogoutButton,
                hasBalanceKeywords = hasBalanceKeywords,
                balanceText = balanceText,
                timeLeftText = timeLeftText,
                isKnownSuccessUrl = knownStatusUrl,
                hasVerifiedInternetAccess = hasInternetCheckPassed
            )
            val lastCardDecision = LastCardByProviderStore.evaluatePortalLoginSuccessForSave(lastCardInput)

            if (!wasCodeSubmitted) {
                val alreadyAuthCheck = SilentPortalLoginService.evaluateAlreadyAuthenticatedState(
                    wasActuallySubmitted = false,
                    snap = inspectorJson,
                    bodySnippet = bodySnippet,
                    fallbackPageUrl = pageUrl,
                    realInternetConfirmed = if (hasInternetCheckPassed) true else null,
                    isValidatedWifiSameNetwork = isValidatedWifiSameNetwork
                )
                if (alreadyAuthCheck.isAlreadyAuthenticated) {
                    val hasUsableBalance = alreadyAuthCheck.balanceText.isNotBlank() ||
                        alreadyAuthCheck.timeLeftText.isNotBlank()
                    return PreviewBalanceExtractionResult(
                        isConfirmedLoginSuccess = true,
                        balanceText = alreadyAuthCheck.balanceText,
                        timeLeftText = alreadyAuthCheck.timeLeftText,
                        statusDetails = alreadyAuthCheck.statusDetails,
                        hasBalanceData = hasUsableBalance,
                        failureReason = SilentLoginShadowDiagnosticStore.REASON_PAGE_LACKS_BALANCE_FIELDS,
                        lastCardDecision = lastCardDecision,
                        alreadyAuthenticated = true,
                        evidences = alreadyAuthCheck.evidences,
                        hasStatusPage = alreadyAuthCheck.hasStatusPage,
                        hasLogoutControl = alreadyAuthCheck.hasLogoutControl,
                        internetCheckPassed = alreadyAuthCheck.internetCheckPassed
                    )
                }
                return PreviewBalanceExtractionResult(
                    isConfirmedLoginSuccess = false,
                    hasBalanceData = false,
                    failureReason = SilentLoginShadowDiagnosticStore.REASON_PAGE_LACKS_BALANCE_FIELDS,
                    lastCardDecision = lastCardDecision,
                    alreadyAuthenticated = false,
                    evidences = emptySet(),
                    hasStatusPage = alreadyAuthCheck.hasStatusPage,
                    hasLogoutControl = alreadyAuthCheck.hasLogoutControl,
                    internetCheckPassed = alreadyAuthCheck.internetCheckPassed
                )
            }

            val confirmedDecision = LastCardByProviderStore.evaluatePortalLoginSuccessForSave(
                lastCardInput.copy(wasActuallySubmitted = true)
            )
            val transitionedAwayFromLogin = !initialLoginUrl.isNullOrBlank() &&
                pageUrl.isNotBlank() &&
                !pageUrl.equals(initialLoginUrl, ignoreCase = true) &&
                !pageUrl.lowercase(Locale.ROOT).contains("/login") &&
                !hasVisibleLoginForm &&
                !hasErrorKeywords

            val isConfirmedSuccess = confirmedDecision.shouldSave &&
                (lastCardDecision.shouldSave ||
                    knownStatusUrl ||
                    hasLogoutButton ||
                    balanceText.isNotBlank() ||
                    timeLeftText.isNotBlank() ||
                    (transitionedAwayFromLogin && (hasBalanceKeywords || hasInternetCheckPassed)))

            val hasUsableBalance = isConfirmedSuccess && (balanceText.isNotBlank() || timeLeftText.isNotBlank())
            return PreviewBalanceExtractionResult(
                isConfirmedLoginSuccess = isConfirmedSuccess,
                balanceText = if (isConfirmedSuccess) balanceText else "",
                timeLeftText = if (isConfirmedSuccess) timeLeftText else "",
                statusDetails = if (isConfirmedSuccess) statusDetails else "",
                hasBalanceData = hasUsableBalance,
                failureReason = SilentLoginShadowDiagnosticStore.REASON_PAGE_LACKS_BALANCE_FIELDS,
                lastCardDecision = lastCardDecision,
                alreadyAuthenticated = false,
                internetCheckPassed = if (hasInternetCheckPassed) true else null
            )
        }

        internal fun buildPreviewBalanceBannerText(
            balanceText: String,
            timeLeftText: String,
            alreadyAuthenticated: Boolean = false
        ): String? {
            if (balanceText.isBlank() && timeLeftText.isBlank()) {
                return if (alreadyAuthenticated) {
                    "✅ أنت مسجل دخول بالفعل — الجلسة نشطة"
                } else {
                    null
                }
            }
            val parts = buildList {
                if (balanceText.isNotBlank()) add("📦 الرصيد: $balanceText")
                if (timeLeftText.isNotBlank()) add("⏳ الصلاحية: $timeLeftText")
            }
            val prefix = if (alreadyAuthenticated) "✅ الجلسة نشطة — " else "✅ تم تسجيل الدخول — "
            return "$prefix${parts.joinToString(" • ")}"
        }

        internal suspend fun handlePreviewConfirmedSuccessAndBalance(
            context: android.content.Context,
            extractionResult: PreviewBalanceExtractionResult,
            pageUrl: String,
            cardCode: String?,
            networkName: String,
            providerKey: String = "",
            attemptSeq: Int = 0,
            attemptIdOverride: String? = null,
            alreadyAuthenticated: Boolean = extractionResult.alreadyAuthenticated,
            cardCodeToRedactOverride: String = "",
            notificationPoster: ((android.content.Context, Int, android.app.Notification) -> Unit)? = null
        ): Boolean {
            if (!extractionResult.isConfirmedLoginSuccess) return false
            val appContext = context.applicationContext
            val app = KartiApplication.fromOrNull(appContext)
            val cleanCode = cardCode?.trim().orEmpty()
            val redactCode = cardCodeToRedactOverride.trim().ifBlank { cleanCode }
            val identity = LastCardByProviderStore.resolveLastCardIdentity(
                context = appContext,
                networkName,
                allowDetectedCoordinatorFallback = true,
                allowAttemptCandidatesWhenDisconnected = false,
                portalUrlHint = pageUrl
            )
            val safeSsid = identity.ssid.ifBlank {
                LastCardByProviderStore.cleanRawSsid(networkName)
            }
            val safeProvider = identity.providerKey.ifBlank {
                providerKey.takeUnless { NetworkIdentityNormalizer.isPortalUrlOrHost(it) }
                    ?.trim()
                    ?.uppercase(Locale.ROOT)
                    .orEmpty()
                    .ifBlank { LastCardByProviderStore.getProviderKey(safeSsid) }
            }

            val hasUsableBalance = extractionResult.balanceText.isNotBlank() ||
                extractionResult.timeLeftText.isNotBlank()

            app?.silentLoginShadowDiagnosticStore?.recordBalanceObservation(
                balanceText = extractionResult.balanceText,
                timeLeftText = extractionResult.timeLeftText,
                loginMode = LoginMode.PREVIEW.name,
                attemptId = attemptIdOverride?.takeIf { it.isNotBlank() } ?: "-",
                sessionId = identity.sessionId.ifBlank { "-" },
                ssid = safeSsid,
                providerKey = safeProvider,
                portalHost = pageUrl,
                cardCodeToRedact = redactCode,
                notAvailableReason = extractionResult.failureReason
            )

            if (hasUsableBalance) {
                app?.settingsDataStore?.saveLastBalanceInfo(
                    balanceText = extractionResult.balanceText,
                    timeLeftText = extractionResult.timeLeftText,
                    networkName = safeSsid,
                    cardCode = cleanCode
                )
                PortalSuccessNotificationHelper.postSuccessNotification(
                    context = appContext,
                    title = if (alreadyAuthenticated) {
                        "✅ أنت مسجل دخول بالفعل على هذه الشبكة"
                    } else {
                        "✅ تم الاتصال بالشبكة"
                    },
                    balanceText = extractionResult.balanceText,
                    timeLeftText = extractionResult.timeLeftText,
                    networkName = safeSsid,
                    cardCode = cleanCode,
                    source = PortalSuccessNotificationHelper.NotificationSource.PREVIEW,
                    alreadyAuthenticated = alreadyAuthenticated,
                    notificationPoster = notificationPoster
                )
            }

            return hasUsableBalance
        }

        internal suspend fun handlePreviewAlreadyAuthenticatedObserved(
            context: android.content.Context,
            extractionResult: PreviewBalanceExtractionResult,
            pageUrl: String,
            unsubmittedCardCode: String?,
            networkName: String,
            providerKey: String = "",
            attemptSeq: Int = 0,
            notificationPoster: ((android.content.Context, Int, android.app.Notification) -> Unit)? = null
        ): String? {
            if (!extractionResult.isConfirmedLoginSuccess || !extractionResult.alreadyAuthenticated) {
                return null
            }
            val appContext = context.applicationContext
            val cleanUnsubmittedCode = unsubmittedCardCode?.trim().orEmpty()
            val identity = LastCardByProviderStore.resolveLastCardIdentity(
                context = appContext,
                networkName,
                allowDetectedCoordinatorFallback = true,
                allowAttemptCandidatesWhenDisconnected = false,
                portalUrlHint = pageUrl
            )
            val safeSsid = identity.ssid.ifBlank {
                LastCardByProviderStore.cleanRawSsid(networkName)
            }
            val safeProvider = identity.providerKey.ifBlank {
                providerKey.takeUnless { NetworkIdentityNormalizer.isPortalUrlOrHost(it) }
                    ?.trim()
                    ?.uppercase(Locale.ROOT)
                    .orEmpty()
                    .ifBlank { LastCardByProviderStore.getProviderKey(safeSsid) }
            }
            val hostEvidence = identity.portalHostEvidence.ifBlank {
                NetworkIdentityNormalizer.extractPortalHostForEvidence(pageUrl)
            }

            // Strict no-save rule: clear pending card code and log explicit skip without writing Last Card.
            CardDispatchCoordinator.clearPendingCode()

            LastCardDiagnosticStore.getInstance(appContext).recordSaveSkippedAlreadyAuthenticatedNoSubmit(
                ssid = safeSsid,
                providerKey = safeProvider,
                identitySource = identity.source,
                storedKey = safeProvider.takeIf { it.isNotBlank() }
                    ?.let { LastCardByProviderStore.codeKey(it) }.orEmpty(),
                maskedCode = LastCardByProviderStore.maskCardCode(cleanUnsubmittedCode),
                networkSessionProviderKey = identity.networkSessionProviderKey,
                portalHostEvidence = hostEvidence
            )

            val recordedAttemptId = SilentLoginAttemptShadowBridge.onPreviewAlreadyAuthenticatedObserved(
                context = appContext,
                fixedSsid = safeSsid,
                fixedProviderKey = safeProvider,
                portalUrlOrHost = pageUrl,
                balanceText = extractionResult.balanceText,
                timeLeftText = extractionResult.timeLeftText,
                statusDetails = extractionResult.statusDetails,
                hasStatusPage = extractionResult.hasStatusPage,
                hasLogoutControl = extractionResult.hasLogoutControl,
                hasBalanceData = extractionResult.hasBalanceData,
                isValidatedWifiSession = LoginVerificationEvidence.ALREADY_AUTHENTICATED_NETWORK_VALIDATED in extractionResult.evidences,
                internetCheckPassed = extractionResult.internetCheckPassed,
                unsubmittedCardCode = cleanUnsubmittedCode
            )

            handlePreviewConfirmedSuccessAndBalance(
                context = appContext,
                extractionResult = extractionResult,
                pageUrl = pageUrl,
                cardCode = "",
                networkName = safeSsid,
                providerKey = safeProvider,
                attemptSeq = attemptSeq,
                attemptIdOverride = recordedAttemptId,
                alreadyAuthenticated = true,
                cardCodeToRedactOverride = cleanUnsubmittedCode,
                notificationPoster = notificationPoster
            )
            return recordedAttemptId
        }

        internal fun saveVerifiedSubmissionLastCard(
            context: android.content.Context,
            wasActuallySubmitted: Boolean,
            isConfirmedStatusPage: Boolean,
            hasPortalError: Boolean,
            submittedCardCode: String?,
            submittedNetworkName: String,
            submittedProviderKey: String,
            submittedIdentitySource: LastCardIdentitySource,
            fallbackNetworkName: String = "",
            pageUrl: String = "",
            attemptId: String = "",
            successEvidence: LastCardSuccessEvidence = LastCardSuccessEvidence.UNKNOWN,
            explicitVerificationInput: PortalSaveVerificationInput? = null
        ): SaveLastCardOutcome? {
            val code = submittedCardCode?.trim().orEmpty()
            val appContext = context.applicationContext
            val effectiveEvidence: LastCardSuccessEvidence

            if (explicitVerificationInput != null) {
                val decision = LastCardByProviderStore.evaluatePortalLoginSuccessForSave(explicitVerificationInput)
                if (!decision.shouldSave) {
                    val diag = LastCardDiagnosticStore.getInstance(appContext)
                    val resolvedForDiag = LastCardByProviderStore.resolveLastCardIdentity(
                        context = appContext,
                        submittedNetworkName,
                        fallbackNetworkName,
                        allowDetectedCoordinatorFallback = true,
                        allowAttemptCandidatesWhenDisconnected = true,
                        portalUrlHint = explicitVerificationInput.pageUrl.ifBlank { pageUrl }
                    )
                    diag.recordSaveRejected(
                        ssid = resolvedForDiag.ssid.ifBlank { submittedNetworkName },
                        providerKey = resolvedForDiag.providerKey.ifBlank { submittedProviderKey },
                        identitySource = resolvedForDiag.source,
                        storedKey = resolvedForDiag.providerKey.ifBlank { submittedProviderKey }
                            .takeIf { it.isNotBlank() }?.let { LastCardByProviderStore.codeKey(it) }.orEmpty(),
                        maskedCode = LastCardByProviderStore.maskCardCode(code),
                        rejectedReason = decision.rejectedReason,
                        networkSessionProviderKey = resolvedForDiag.networkSessionProviderKey,
                        portalHostEvidence = NetworkIdentityNormalizer.extractPortalHostForEvidence(
                            explicitVerificationInput.pageUrl.ifBlank { pageUrl }
                        ),
                        reason = decision.reasonMessage.ifBlank { decision.rejectedReason.name }
                    )
                    return null
                }
                effectiveEvidence = decision.evidence
            } else {
                if (!wasActuallySubmitted || !isConfirmedStatusPage || hasPortalError) {
                    return null
                }
                effectiveEvidence = successEvidence
            }

            if (code.isBlank()) return null

            val liveIdentity = LastCardByProviderStore.resolveLastCardIdentity(
                context = appContext,
                submittedNetworkName,
                fallbackNetworkName,
                allowDetectedCoordinatorFallback = true,
                allowAttemptCandidatesWhenDisconnected = true,
                portalUrlHint = pageUrl
            )
            val finalSsid = liveIdentity.ssid.ifBlank {
                submittedNetworkName.takeUnless { NetworkIdentityNormalizer.isPortalUrlOrHost(it) }.orEmpty()
            }
            val finalProvider = liveIdentity.providerKey.ifBlank {
                submittedProviderKey.takeUnless { NetworkIdentityNormalizer.isPortalUrlOrHost(it) }
                    .orEmpty()
                    .ifBlank { NetworkIdentityNormalizer.providerKey(finalSsid) }
            }
            val finalSource = if (liveIdentity.source != LastCardIdentitySource.NONE) {
                liveIdentity.source
            } else {
                submittedIdentitySource
            }
            return LastCardByProviderStore.saveSuccessfulCardForAttempt(
                context = appContext,
                fixedSsid = finalSsid,
                fixedProviderKey = finalProvider,
                cardCode = code,
                identitySource = finalSource,
                sessionId = liveIdentity.sessionId,
                attemptId = attemptId,
                portalHostEvidence = liveIdentity.portalHostEvidence,
                portalUrlEvidence = pageUrl,
                successEvidence = effectiveEvidence
            )
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun PortalBrowserScreen(
    initialShowScanner: Boolean,
    initialPrefillCode: String?,
    initialAutoSubmitOnLock: Boolean,
    initialForceAutoClick: Boolean,
    networkName: String,
    settings: KartiSettings,
    onConsumeScannerTrigger: () -> Unit,
    onConsumePrefillCode: () -> Unit,
    onClosePortal: () -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    val startGatewayUrl = remember { WifiPortalHelper.resolvePortalStartUrl(context) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var currentUrl by remember { mutableStateOf(startGatewayUrl) }
    var initialLoginUrl by remember { mutableStateOf<String?>(null) }
    var trustedPortalHost by remember {
        mutableStateOf(PortalBrowserActivity.extractCleanHost(startGatewayUrl))
    }
    var isPageLoading by remember { mutableStateOf(true) }
    var loadProgress by remember { mutableIntStateOf(15) }
    var usedProbeFallback by remember { mutableStateOf(false) }
    var loadErrorMessage by remember { mutableStateOf<String?>(null) }

    var showScannerOverlay by remember { mutableStateOf(initialShowScanner) }
    var autoSubmitOnLock by remember { mutableStateOf(initialAutoSubmitOnLock) }
    var forceAutoClick by remember { mutableStateOf(initialForceAutoClick) }
    var pendingInjectionCode by remember { mutableStateOf(initialPrefillCode) }
    var injectionAttempts by remember { mutableIntStateOf(0) }
    var hasSubmittedCode by remember { mutableStateOf(false) }
    var lastSubmittedCode by remember { mutableStateOf<String?>(null) }
    var submittedCardCode by remember { mutableStateOf<String?>(null) }
    var submittedNetworkName by remember { mutableStateOf("") }
    var submittedProviderKey by remember { mutableStateOf("") }
    var submittedIdentitySource by remember { mutableStateOf(LastCardIdentitySource.NONE) }
    var submissionAttemptSeq by remember { mutableIntStateOf(0) }
    var savedSuccessForCurrentSubmission by remember { mutableStateOf(false) }
    var hasRecordedBalanceForSubmission by remember { mutableStateOf(false) }
    var lastRecordedUnavailableSignature by remember { mutableStateOf("") }
    var lastRecordedAlreadyAuthSignature by remember { mutableStateOf("") }
    var lastUnsubmittedScannedCode by remember { mutableStateOf(initialPrefillCode) }
    var isAlreadyAuthenticatedSession by remember { mutableStateOf(false) }
    var isOnBalancePage by remember { mutableStateOf(false) }
    var balancePromptDismissed by remember { mutableStateOf(false) }
    var portalErrorDetected by remember { mutableStateOf(false) }
    var statusBannerText by remember { mutableStateOf<String?>(null) }
    var previewShadowHandle by remember { mutableStateOf<SilentLoginAttemptShadowBridge.ShadowAttemptHandle?>(null) }
    var reportedPreviewTerminalSeq by remember { mutableIntStateOf(0) }

    var hasCameraPermission by remember {
        mutableStateOf(PermissionHelper.isCameraGranted(context))
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
        if (!granted) {
            Toast.makeText(context, "يمكنك اختيار صورة الكرت من المعرض أو منح صلاحية الكاميرا", Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(initialShowScanner, initialAutoSubmitOnLock, initialForceAutoClick) {
        autoSubmitOnLock = initialAutoSubmitOnLock
        if (initialForceAutoClick) {
            forceAutoClick = true
        }
        if (initialShowScanner) {
            showScannerOverlay = true
            onConsumeScannerTrigger()
        }
    }

    LaunchedEffect(initialPrefillCode) {
        if (!initialPrefillCode.isNullOrBlank()) {
            pendingInjectionCode = initialPrefillCode
            lastUnsubmittedScannedCode = initialPrefillCode
            injectionAttempts = 0
            portalErrorDetected = false
            isOnBalancePage = false
            isAlreadyAuthenticatedSession = false
            balancePromptDismissed = false
            hasRecordedBalanceForSubmission = false
            lastRecordedUnavailableSignature = ""
            onConsumePrefillCode()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            val activeHandle = previewShadowHandle
            val activeSeq = submissionAttemptSeq
            if (activeHandle != null && reportedPreviewTerminalSeq != activeSeq) {
                SilentLoginAttemptShadowBridge.onCancelledObserved(
                    context = context.applicationContext,
                    handle = activeHandle,
                    currentServiceAttemptSeq = activeSeq.toLong(),
                    cancelReason = "preview_closed"
                )
            }
        }
    }

    fun evaluatePortalState(view: WebView?, isFinalBalanceRetry: Boolean = false) {
        val wv = view ?: return
        val liveUrl = wv.url?.takeIf { it.isNotBlank() } ?: currentUrl
        if (!PortalBrowserActivity.isSafePortalHostForJs(liveUrl, trustedPortalHost, startGatewayUrl)) {
            return
        }

        wv.evaluateJavascript(WifiPortalHelper.buildSilentInspectorScript()) { raw ->
            val cleaned = raw?.trim()?.let {
                if (it.startsWith("\"") && it.endsWith("\"")) {
                    runCatching { JSONObject("{\"v\":$it}").getString("v") }.getOrDefault(it)
                } else it
            }

            val json = cleaned?.let { runCatching { JSONObject(it) }.getOrNull() }
            if (json == null || json.optBoolean("jsError", false)) {
                val timeoutResult = PortalBrowserActivity.evaluatePreviewPortalObservation(
                    pageUrl = liveUrl,
                    initialLoginUrl = initialLoginUrl,
                    wasCodeSubmitted = hasSubmittedCode,
                    inspectorJson = json
                )
                if (timeoutResult.isConfirmedLoginSuccess &&
                    !hasRecordedBalanceForSubmission &&
                    lastRecordedUnavailableSignature != "${submissionAttemptSeq}_timeout"
                ) {
                    lastRecordedUnavailableSignature = "${submissionAttemptSeq}_timeout"
                    statusBannerText = statusBannerText ?: "تم تسجيل الدخول — تعذر قراءة الرصيد"
                    val activePreviewSeq = submissionAttemptSeq
                    val activeShadowHandle = previewShadowHandle
                    val activeCodeForShadow = submittedCardCode ?: lastSubmittedCode.orEmpty()
                    if (hasSubmittedCode && activeShadowHandle != null && reportedPreviewTerminalSeq != activePreviewSeq) {
                        reportedPreviewTerminalSeq = activePreviewSeq
                        SilentLoginAttemptShadowBridge.onVerifying(
                            context = context.applicationContext,
                            handle = activeShadowHandle,
                            currentServiceAttemptSeq = activePreviewSeq.toLong(),
                            movedAwayFromLogin = !initialLoginUrl.isNullOrBlank() &&
                                !liveUrl.equals(initialLoginUrl, ignoreCase = true),
                            portalUrlOrHost = liveUrl
                        )
                        SilentLoginAttemptShadowBridge.onSuccessObserved(
                            context = context.applicationContext,
                            handle = activeShadowHandle,
                            currentServiceAttemptSeq = activePreviewSeq.toLong(),
                            portalUrlOrHost = liveUrl,
                            isKnownSuccessUrl = WifiPortalHelper.isBalanceOrStatusUrl(liveUrl),
                            cardCodeToRedact = activeCodeForShadow
                        )
                    }
                    coroutineScope.launch {
                        PortalBrowserActivity.handlePreviewConfirmedSuccessAndBalance(
                            context = context.applicationContext,
                            extractionResult = timeoutResult,
                            pageUrl = liveUrl,
                            cardCode = submittedCardCode ?: lastSubmittedCode,
                            networkName = submittedNetworkName.ifBlank { networkName },
                            providerKey = submittedProviderKey,
                            attemptSeq = activePreviewSeq,
                            attemptIdOverride = activeShadowHandle?.shadowAttemptId
                        )
                    }
                }
                return@evaluateJavascript
            }

            wv.evaluateJavascript(
                "(function(){try{return (document.body&&document.body.innerText)?document.body.innerText.slice(0,1600):'';}catch(e){return '';}})()"
            ) { rawBody ->
                val bodySnippet = rawBody?.trim()?.let {
                    if (it.startsWith("\"") && it.endsWith("\"")) {
                        runCatching { JSONObject("{\"v\":$it}").getString("v") }.getOrDefault("")
                    } else it
                }.orEmpty()

                val extractedError = json.optString("errorMessage", "").trim()
                val alertMsg = json.optString("alertMessage", "").trim()
                val pageUrl = json.optString("url", liveUrl)
                val currentNetSession = KartiApplication.fromOrNull(context.applicationContext)
                    ?.networkSessionRepository
                    ?.currentSession
                    ?.value
                val isValidatedSameWifi = currentNetSession != null &&
                    currentNetSession.isWifiConnected &&
                    currentNetSession.networkHandle >= 0L &&
                    currentNetSession.isValidated &&
                    !currentNetSession.isCaptive
                val observation = PortalBrowserActivity.evaluatePreviewPortalObservation(
                    pageUrl = pageUrl,
                    initialLoginUrl = initialLoginUrl,
                    wasCodeSubmitted = hasSubmittedCode,
                    inspectorJson = json,
                    bodySnippet = bodySnippet,
                    isValidatedWifiSameNetwork = isValidatedSameWifi
                )
                val decision = observation.lastCardDecision

                // If user logged out and portal now presents a login form, clear already-authenticated mode
                if (!hasSubmittedCode && (json.optBoolean("hasLoginInput", false) || json.optBoolean("hasVisibleLoginForm", false) || json.optBoolean("hasLoginButton", false))) {
                    isAlreadyAuthenticatedSession = false
                    isOnBalancePage = false
                    lastRecordedAlreadyAuthSignature = ""
                }

                if (decision.rejectedReason == LastCardSaveRejectedReason.PORTAL_ERROR_DETECTED && hasSubmittedCode) {
                    portalErrorDetected = true
                    isOnBalancePage = false
                    isAlreadyAuthenticatedSession = false
                    statusBannerText = extractedError.ifBlank { alertMsg }.ifBlank {
                        "لم يتم قبول الكود — تأكد من الرقم أو امسح كرتاً آخر"
                    }
                    val activePreviewSeq = submissionAttemptSeq
                    val activeShadowHandle = previewShadowHandle
                    if (activeShadowHandle != null && reportedPreviewTerminalSeq != activePreviewSeq) {
                        reportedPreviewTerminalSeq = activePreviewSeq
                        SilentLoginAttemptShadowBridge.onFailureObserved(
                            context = context.applicationContext,
                            handle = activeShadowHandle,
                            currentServiceAttemptSeq = activePreviewSeq.toLong(),
                            rawPortalMessage = statusBannerText.orEmpty(),
                            portalUrlOrHost = pageUrl,
                            cardCodeToRedact = submittedCardCode.orEmpty()
                        )
                    }
                    LastCardDiagnosticStore.getInstance(context.applicationContext).recordSaveRejected(
                        ssid = submittedNetworkName,
                        providerKey = submittedProviderKey,
                        identitySource = submittedIdentitySource,
                        storedKey = submittedProviderKey.takeIf { it.isNotBlank() }
                            ?.let { LastCardByProviderStore.codeKey(it) }.orEmpty(),
                        maskedCode = LastCardByProviderStore.maskCardCode(submittedCardCode.orEmpty()),
                        rejectedReason = LastCardSaveRejectedReason.PORTAL_ERROR_DETECTED,
                        portalHostEvidence = NetworkIdentityNormalizer.extractPortalHostForEvidence(pageUrl),
                        reason = statusBannerText.orEmpty()
                    )
                    return@evaluateJavascript
                }

                if (observation.isConfirmedLoginSuccess) {
                    isOnBalancePage = true
                    portalErrorDetected = false

                    if (observation.alreadyAuthenticated && !hasSubmittedCode) {
                        isAlreadyAuthenticatedSession = true
                        val alreadyBanner = PortalBrowserActivity.buildPreviewBalanceBannerText(
                            balanceText = observation.balanceText,
                            timeLeftText = observation.timeLeftText,
                            alreadyAuthenticated = true
                        )
                        statusBannerText = alreadyBanner

                        val alreadyAuthSig = "${pageUrl}_${lastUnsubmittedScannedCode.orEmpty()}"
                        if (lastRecordedAlreadyAuthSignature != alreadyAuthSig) {
                            lastRecordedAlreadyAuthSignature = alreadyAuthSig
                            hasRecordedBalanceForSubmission = observation.hasBalanceData
                            coroutineScope.launch {
                                PortalBrowserActivity.handlePreviewAlreadyAuthenticatedObserved(
                                    context = context.applicationContext,
                                    extractionResult = observation,
                                    pageUrl = pageUrl,
                                    unsubmittedCardCode = lastUnsubmittedScannedCode,
                                    networkName = networkName,
                                    attemptSeq = submissionAttemptSeq
                                )
                            }
                        }
                        context.stopService(Intent(context, OverlayBubbleService::class.java))
                        return@evaluateJavascript
                    }

                    isAlreadyAuthenticatedSession = false
                    val confirmedCode = submittedCardCode?.trim()
                    val activePreviewSeq = submissionAttemptSeq
                    val activeShadowHandle = previewShadowHandle
                    if (hasSubmittedCode && activeShadowHandle != null && reportedPreviewTerminalSeq != activePreviewSeq) {
                        reportedPreviewTerminalSeq = activePreviewSeq
                        SilentLoginAttemptShadowBridge.onVerifying(
                            context = context.applicationContext,
                            handle = activeShadowHandle,
                            currentServiceAttemptSeq = activePreviewSeq.toLong(),
                            movedAwayFromLogin = !initialLoginUrl.isNullOrBlank() &&
                                !pageUrl.equals(initialLoginUrl, ignoreCase = true),
                            portalUrlOrHost = pageUrl
                        )
                        SilentLoginAttemptShadowBridge.onSuccessObserved(
                            context = context.applicationContext,
                            handle = activeShadowHandle,
                            currentServiceAttemptSeq = activePreviewSeq.toLong(),
                            portalUrlOrHost = pageUrl,
                            balanceText = observation.balanceText,
                            timeLeftText = observation.timeLeftText,
                            statusDetails = observation.statusDetails,
                            hasStatusPageDom = !json.optBoolean("hasLoginInput", true) &&
                                !json.optBoolean("hasErrorKeywords", false) &&
                                (json.optBoolean("hasLogoutButton", false) ||
                                    json.optBoolean("hasBalanceKeywords", false) ||
                                    observation.statusDetails.isNotBlank()),
                            hasLogoutControl = json.optBoolean("hasLogoutButton", false),
                            hasBalanceData = observation.hasBalanceData,
                            isKnownSuccessUrl = WifiPortalHelper.isBalanceOrStatusUrl(pageUrl),
                            cardCodeToRedact = confirmedCode ?: lastSubmittedCode.orEmpty()
                        )
                    }
                    if (hasSubmittedCode && !confirmedCode.isNullOrBlank() && !savedSuccessForCurrentSubmission) {
                        savedSuccessForCurrentSubmission = true
                        val verificationInput = PortalSaveVerificationInput(
                            wasActuallySubmitted = hasSubmittedCode,
                            pageUrl = pageUrl,
                            hasLoginInput = json.optBoolean("hasLoginInput", true),
                            bodyText = bodySnippet,
                            hasErrorKeywords = json.optBoolean("hasErrorKeywords", false),
                            errorMessage = extractedError,
                            alertMessage = alertMsg,
                            hasLogoutControl = json.optBoolean("hasLogoutButton", false),
                            hasBalanceKeywords = json.optBoolean("hasBalanceKeywords", false),
                            balanceText = observation.balanceText,
                            timeLeftText = observation.timeLeftText,
                            isKnownSuccessUrl = WifiPortalHelper.isBalanceOrStatusUrl(pageUrl),
                            hasVerifiedInternetAccess = false
                        )
                        val saveOutcome = PortalBrowserActivity.saveVerifiedSubmissionLastCard(
                            context = context.applicationContext,
                            wasActuallySubmitted = hasSubmittedCode,
                            isConfirmedStatusPage = decision.shouldSave,
                            hasPortalError = false,
                            submittedCardCode = confirmedCode,
                            submittedNetworkName = submittedNetworkName,
                            submittedProviderKey = submittedProviderKey,
                            submittedIdentitySource = submittedIdentitySource,
                            fallbackNetworkName = networkName,
                            pageUrl = pageUrl,
                            attemptId = activeShadowHandle?.shadowAttemptId ?: "browser_$activePreviewSeq",
                            successEvidence = decision.evidence,
                            explicitVerificationInput = verificationInput
                        )
                        val confirmedSsid = saveOutcome?.ssid?.ifBlank { submittedNetworkName }
                            ?: submittedNetworkName
                        if (saveOutcome?.saved == true) {
                            CardDispatchCoordinator.markPortalLoginSuccess(
                                context = context.applicationContext,
                                code = confirmedCode,
                                confirmedNetworkName = confirmedSsid
                            )
                        }
                    }

                    val balanceBanner = PortalBrowserActivity.buildPreviewBalanceBannerText(
                        balanceText = observation.balanceText,
                        timeLeftText = observation.timeLeftText
                    )
                    if (observation.hasBalanceData) {
                        statusBannerText = balanceBanner
                        if (!hasRecordedBalanceForSubmission) {
                            hasRecordedBalanceForSubmission = true
                            coroutineScope.launch {
                                PortalBrowserActivity.handlePreviewConfirmedSuccessAndBalance(
                                    context = context.applicationContext,
                                    extractionResult = observation,
                                    pageUrl = pageUrl,
                                    cardCode = confirmedCode ?: lastSubmittedCode,
                                    networkName = submittedNetworkName.ifBlank { networkName },
                                    providerKey = submittedProviderKey,
                                    attemptSeq = activePreviewSeq,
                                    attemptIdOverride = activeShadowHandle?.shadowAttemptId
                                )
                            }
                        }
                    } else if (!isFinalBalanceRetry) {
                        // Portal may still be redirecting (e.g. /alogin.html -> /status); inspect once more before recording unavailable.
                        coroutineScope.launch {
                            delay(1_200L)
                            if (!hasRecordedBalanceForSubmission) {
                                evaluatePortalState(wv, isFinalBalanceRetry = true)
                            }
                        }
                    } else {
                        val unavailableSig = "${activePreviewSeq}_${pageUrl}"
                        statusBannerText = statusBannerText ?: "تم تسجيل الدخول — تعذر قراءة الرصيد"
                        if (!hasRecordedBalanceForSubmission && lastRecordedUnavailableSignature != unavailableSig) {
                            lastRecordedUnavailableSignature = unavailableSig
                            coroutineScope.launch {
                                PortalBrowserActivity.handlePreviewConfirmedSuccessAndBalance(
                                    context = context.applicationContext,
                                    extractionResult = observation,
                                    pageUrl = pageUrl,
                                    cardCode = confirmedCode ?: lastSubmittedCode,
                                    networkName = submittedNetworkName.ifBlank { networkName },
                                    providerKey = submittedProviderKey,
                                    attemptSeq = activePreviewSeq,
                                    attemptIdOverride = activeShadowHandle?.shadowAttemptId
                                )
                            }
                        }
                    }

                    // Stop floating bubble once connected to balance/status page
                    context.stopService(Intent(context, OverlayBubbleService::class.java))
                } else if (hasSubmittedCode && decision.rejectedReason != LastCardSaveRejectedReason.NONE) {
                    LastCardDiagnosticStore.getInstance(context.applicationContext).recordSaveRejected(
                        ssid = submittedNetworkName,
                        providerKey = submittedProviderKey,
                        identitySource = submittedIdentitySource,
                        storedKey = submittedProviderKey.takeIf { it.isNotBlank() }
                            ?.let { LastCardByProviderStore.codeKey(it) }.orEmpty(),
                        maskedCode = LastCardByProviderStore.maskCardCode(submittedCardCode.orEmpty()),
                        rejectedReason = decision.rejectedReason,
                        portalHostEvidence = NetworkIdentityNormalizer.extractPortalHostForEvidence(pageUrl),
                        reason = decision.reasonMessage.ifBlank { decision.rejectedReason.name }
                    )
                }
            }
        }
    }

    fun tryInjectPendingCode(view: WebView?) {
        val code = pendingInjectionCode ?: return
        val wv = view ?: return
        if (injectionAttempts >= 3) return
        val liveUrl = wv.url?.takeIf { it.isNotBlank() } ?: currentUrl
        if (!PortalBrowserActivity.isSafePortalHostForJs(liveUrl, trustedPortalHost, startGatewayUrl)) {
            return
        }

        if (!forceAutoClick && !settings.autoFillEnabled) {
            pendingInjectionCode = null
            CardDispatchCoordinator.copyToClipboard(context, code, showToast = false)
            statusBannerText = "التعبئة التلقائية متوقفة — تم نسخ الكود ($code)"
            return
        }

        injectionAttempts++
        val script = WifiPortalHelper.buildAutoFillAndSubmitScript(
            code = code,
            autoClick = forceAutoClick || settings.autoClickEnabled
        )
        wv.evaluateJavascript(script) { raw ->
            val cleaned = raw?.trim()?.let {
                if (it.startsWith("\"") && it.endsWith("\"")) {
                    runCatching { JSONObject("{\"v\":$it}").getString("v") }.getOrDefault(it)
                } else it
            } ?: return@evaluateJavascript

            val json = runCatching { JSONObject(cleaned) }.getOrNull() ?: return@evaluateJavascript
            val filled = json.optBoolean("filled", false)
            val submitted = json.optBoolean("submitted", false)

            if (filled) {
                pendingInjectionCode = null
                lastSubmittedCode = code
                savedSuccessForCurrentSubmission = false
                hasRecordedBalanceForSubmission = false
                lastRecordedUnavailableSignature = ""
                isAlreadyAuthenticatedSession = false
                portalErrorDetected = false
                if (submitted) {
                    lastUnsubmittedScannedCode = null
                    submissionAttemptSeq++
                    val identity = LastCardByProviderStore.resolveLastCardIdentity(
                        context = context.applicationContext,
                        networkName,
                        allowDetectedCoordinatorFallback = true,
                        allowAttemptCandidatesWhenDisconnected = true,
                        portalUrlHint = currentUrl
                    )
                    submittedCardCode = code
                    submittedNetworkName = identity.ssid
                    submittedProviderKey = identity.providerKey
                    submittedIdentitySource = identity.source
                    hasSubmittedCode = true
                    previewShadowHandle = SilentLoginAttemptShadowBridge.onPreviewAttemptSubmitted(
                        context = context.applicationContext,
                        previewAttemptSeq = submissionAttemptSeq.toLong(),
                        cardCode = code,
                        fixedSsid = identity.ssid,
                        fixedProviderKey = identity.providerKey,
                        portalUrlOrHost = liveUrl
                    )
                    statusBannerText = "تم إدخال الكود ($code) والضغط على زر الدخول..."
                    coroutineScope.launch {
                        delay(650L)
                        evaluatePortalState(wv)
                        delay(800L)
                        if (!isOnBalancePage && !portalErrorDetected) {
                            evaluatePortalState(wv)
                        }
                    }
                } else {
                    submittedCardCode = null
                    submittedNetworkName = ""
                    submittedProviderKey = ""
                    submittedIdentitySource = LastCardIdentitySource.NONE
                    hasSubmittedCode = false
                    statusBannerText = "تم تعبئة الكود ($code) — اضغط دخول من الصفحة"
                }
            } else if (!isPageLoading && injectionAttempts >= 3) {
                pendingInjectionCode = null
                CardDispatchCoordinator.copyToClipboard(context, code, showToast = false)
                statusBannerText = "لم يُعثر على حقل الإدخال تلقائياً — تم نسخ الكود ($code)"
                evaluatePortalState(wv)
            }
        }
    }

    // Attempt immediate injection if page is already loaded when code arrives
    LaunchedEffect(pendingInjectionCode, isPageLoading) {
        val code = pendingInjectionCode
        if (!code.isNullOrBlank() && !isPageLoading && webViewRef != null) {
            delay(30L)
            tryInjectPendingCode(webViewRef)
        }
    }

    BackHandler {
        when {
            showScannerOverlay -> showScannerOverlay = false
            webViewRef?.canGoBack() == true -> webViewRef?.goBack()
            else -> onClosePortal()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBg)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top Portal Control Bar
            Surface(
                color = DeepNavySurface,
                tonalElevation = 4.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.windowInsetsPadding(WindowInsets.statusBars)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        IconButton(
                            onClick = onClosePortal,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("portal_close_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "إغلاق البوابة",
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        }

                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Wifi,
                                    contentDescription = null,
                                    tint = if (isOnBalancePage) EmeraldPrimary else CyanSecondary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = networkName.ifBlank { "بوابة الشبكة" },
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = if (isOnBalancePage) "صفحة الرصيد ومعلومات الاشتراك" else currentUrl,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isOnBalancePage) EmeraldPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        FilledTonalButton(
                            onClick = { showScannerOverlay = true },
                            modifier = Modifier
                                .height(40.dp)
                                .testTag("portal_rescan_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.QrCodeScanner,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("مسح كرت", style = MaterialTheme.typography.labelMedium)
                        }

                        IconButton(
                            onClick = {
                                loadErrorMessage = null
                                webViewRef?.reload()
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("portal_refresh_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "تحديث الصفحة",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    if (isPageLoading) {
                        LinearProgressIndicator(
                            progress = { (loadProgress / 100f).coerceIn(0.05f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp),
                            color = EmeraldPrimary,
                            trackColor = ElevatedNavyCard
                        )
                    }
                }
            }

            // Status / Feedback Strip
            AnimatedVisibility(visible = statusBannerText != null) {
                Surface(
                    color = if (portalErrorDetected) AmberWarning.copy(alpha = 0.16f) else ElevatedNavyCard,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = if (portalErrorDetected) Icons.Default.WarningAmber else Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = if (portalErrorDetected) AmberWarning else EmeraldPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = statusBannerText.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        if (portalErrorDetected) {
                            FilledTonalButton(
                                onClick = {
                                    portalErrorDetected = false
                                    showScannerOverlay = true
                                },
                                modifier = Modifier
                                    .height(36.dp)
                                    .testTag("portal_error_rescan_button")
                            ) {
                                Text("مسح كرت آخر", style = MaterialTheme.typography.labelSmall)
                            }
                        } else if (lastSubmittedCode != null) {
                            IconButton(
                                onClick = {
                                    CardDispatchCoordinator.copyToClipboard(context, lastSubmittedCode!!)
                                },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ContentCopy,
                                    contentDescription = "نسخ الكود",
                                    tint = CyanSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Main Portal WebView Container
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            WifiPortalHelper.configurePortalWebView(this)
                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                    loadProgress = newProgress
                                    isPageLoading = newProgress < 100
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
                                    val uri = request?.url ?: return false
                                    val scheme = uri.scheme?.lowercase().orEmpty()
                                    if (scheme == "http" || scheme == "https") {
                                        return false
                                    }
                                    runCatching {
                                        ctx.startActivity(
                                            Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        )
                                    }
                                    return true
                                }

                                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                    super.onPageStarted(view, url, favicon)
                                    isPageLoading = true
                                    loadErrorMessage = null
                                    if (!url.isNullOrBlank()) {
                                        currentUrl = url
                                        val cleanHost = PortalBrowserActivity.extractCleanHost(url)
                                        if (!url.startsWith(WifiPortalHelper.CAPTIVE_PROBE_URL, ignoreCase = true) &&
                                            !PortalBrowserActivity.isExternalNonPortalHost(cleanHost)
                                        ) {
                                            if (initialLoginUrl == null && !WifiPortalHelper.isBalanceOrStatusUrl(url)) {
                                                initialLoginUrl = url
                                            }
                                            if (!isOnBalancePage &&
                                                (trustedPortalHost.isBlank() ||
                                                    trustedPortalHost == PortalBrowserActivity.extractCleanHost(startGatewayUrl))
                                            ) {
                                                trustedPortalHost = cleanHost
                                            }
                                        }
                                    }
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    super.onPageFinished(view, url)
                                    isPageLoading = false
                                    loadProgress = 100
                                    if (!url.isNullOrBlank()) {
                                        currentUrl = url
                                        val cleanHost = PortalBrowserActivity.extractCleanHost(url)
                                        if (!url.startsWith(WifiPortalHelper.CAPTIVE_PROBE_URL, ignoreCase = true) &&
                                            !PortalBrowserActivity.isExternalNonPortalHost(cleanHost) &&
                                            !isOnBalancePage &&
                                            (trustedPortalHost.isBlank() ||
                                                trustedPortalHost == PortalBrowserActivity.extractCleanHost(startGatewayUrl))
                                        ) {
                                            trustedPortalHost = cleanHost
                                        }
                                    }
                                    val liveUrl = url?.takeIf { it.isNotBlank() } ?: currentUrl
                                    if (PortalBrowserActivity.isSafePortalHostForJs(
                                            liveUrl,
                                            trustedPortalHost,
                                            startGatewayUrl
                                        )
                                    ) {
                                        if (pendingInjectionCode != null) {
                                            tryInjectPendingCode(view)
                                        }
                                        val transitionedFromLogin = !initialLoginUrl.isNullOrBlank() &&
                                            !liveUrl.equals(initialLoginUrl, ignoreCase = true)
                                        if (hasSubmittedCode ||
                                            WifiPortalHelper.isBalanceOrStatusUrl(liveUrl) ||
                                            transitionedFromLogin ||
                                            (!portalErrorDetected && pendingInjectionCode == null)
                                        ) {
                                            evaluatePortalState(view)
                                        }
                                    }
                                }

                                override fun onReceivedError(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                    error: WebResourceError?
                                ) {
                                    super.onReceivedError(view, request, error)
                                    if (request?.isForMainFrame == true) {
                                        if (!usedProbeFallback) {
                                            usedProbeFallback = true
                                            WifiPortalHelper.bindToWifiNetwork(ctx)
                                            view?.loadUrl(WifiPortalHelper.CAPTIVE_PROBE_URL)
                                        } else {
                                            isPageLoading = false
                                            loadErrorMessage = "تعذر فتح صفحة بوابة الشبكة تلقائياً. تأكد من اتصالك بشبكة الواي فاي."
                                        }
                                    }
                                }
                            }
                            webViewRef = this
                            loadUrl(startGatewayUrl)
                        }
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(WindowInsets.navigationBars)
                )

                // Connection Error Overlay
                if (loadErrorMessage != null) {
                    Surface(
                        color = MidnightBg.copy(alpha = 0.94f),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(24.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector = Icons.Default.WarningAmber,
                                contentDescription = null,
                                tint = AmberWarning,
                                modifier = Modifier.size(48.dp)
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = loadErrorMessage!!,
                                style = MaterialTheme.typography.bodyLarge,
                                color = Color.White
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(
                                    onClick = {
                                        loadErrorMessage = null
                                        usedProbeFallback = false
                                        WifiPortalHelper.bindToWifiNetwork(context)
                                        webViewRef?.loadUrl(WifiPortalHelper.resolvePortalStartUrl(context))
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = EmeraldPrimary,
                                        contentColor = MidnightBg
                                    )
                                ) {
                                    Text("إعادة المحاولة", fontWeight = FontWeight.Bold)
                                }
                                OutlinedButton(onClick = { CardDispatchCoordinator.openWifiSettings(context) }) {
                                    Text("إعدادات الواي فاي")
                                }
                            }
                        }
                    }
                }
            }
        }

        // Balance / Status Page Choice Card
        AnimatedVisibility(
            visible = isOnBalancePage && !balancePromptDismissed && !showScannerOverlay,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(14.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = DeepNavySurface,
                tonalElevation = 10.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, EmeraldPrimary.copy(alpha = 0.55f), RoundedCornerShape(22.dp))
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = EmeraldPrimary,
                            modifier = Modifier.size(22.dp)
                        )
                        Text(
                            text = if (isAlreadyAuthenticatedSession && !hasSubmittedCode) {
                                "أنت مسجل دخول بالفعل — الجلسة نشطة"
                            } else {
                                "تم تسجيل الدخول — صفحة الرصيد"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            color = EmeraldPrimary
                        )
                    }

                    if (!lastSubmittedCode.isNullOrBlank() && hasSubmittedCode) {
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Text(
                                text = lastSubmittedCode!!,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.Bold,
                                fontSize = 18.sp,
                                color = Color.White
                            )
                        }
                    }

                    Text(
                        text = if (isAlreadyAuthenticatedSession && !hasSubmittedCode) {
                            "هذه الشبكة مفعّلة مسبقاً، لم يتم إرسال كرت جديد ويمكنك متابعة تفاصيل الرصيد أو إغلاق النافذة."
                        } else {
                            "يمكنك متابعة قراءة تفاصيل الرصيد والوقت المتبقي على الصفحة، أو إغلاق النافذة الآن."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = { balancePromptDismissed = true },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("portal_continue_balance_button"),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = EmeraldPrimary,
                                contentColor = MidnightBg
                            )
                        ) {
                            Icon(
                                imageVector = Icons.Default.Visibility,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("متابعة قراءة الرصيد", fontWeight = FontWeight.Bold)
                        }

                        OutlinedButton(
                            onClick = onClosePortal,
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("portal_balance_close_button")
                        ) {
                            Text("إغلاق")
                        }
                    }
                }
            }
        }

        // Camera + Gallery Scanner Window Directly Above the Portal Page
        AnimatedVisibility(
            visible = showScannerOverlay,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            PortalOverlayScannerSheet(
                hasCameraPermission = hasCameraPermission,
                initialTorchEnabled = settings.autoFlashEnabled,
                vibrationEnabled = settings.vibrationEnabled,
                autoSubmitOnLock = autoSubmitOnLock,
                networkName = networkName,
                onRequestCameraPermission = {
                    cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                },
                onCodeLocked = { code, confidence ->
                    CardDispatchCoordinator.saveScannedCardToHistory(
                        context = context,
                        code = code,
                        confidence = confidence,
                        submitted = false
                    )
                    forceAutoClick = true
                    autoSubmitOnLock = false
                    pendingInjectionCode = code
                    lastUnsubmittedScannedCode = code
                    injectionAttempts = 0
                    portalErrorDetected = false
                    isOnBalancePage = false
                    isAlreadyAuthenticatedSession = false
                    balancePromptDismissed = false
                    showScannerOverlay = false
                },
                onSilentLogin = { code, confidence ->
                    showScannerOverlay = false
                    CardDispatchCoordinator.startSilentLogin(
                        context = context,
                        code = code,
                        confidence = confidence
                    )
                    onClosePortal()
                },
                onDismiss = {
                    autoSubmitOnLock = false
                    showScannerOverlay = false
                }
            )
        }
    }
}

@Composable
private fun PortalOverlayScannerSheet(
    hasCameraPermission: Boolean,
    initialTorchEnabled: Boolean,
    vibrationEnabled: Boolean,
    autoSubmitOnLock: Boolean,
    networkName: String,
    onRequestCameraPermission: () -> Unit,
    onCodeLocked: (String, Float) -> Unit,
    onSilentLogin: (String, Float) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()

    var torchEnabled by rememberSaveable { mutableStateOf(initialTorchEnabled) }
    var boundCamera by remember { mutableStateOf<Camera?>(null) }

    // Live camera scanning state (transient)
    var liveScanState by remember { mutableStateOf<OcrScanState>(OcrScanState.Scanning()) }

    // Separated extracted code state — persists across Photo Picker return and camera cleanup
    val lockedCodeState = rememberSaveable { mutableStateOf<String?>(null) }
    val lockedConfidenceState = rememberSaveable { mutableFloatStateOf(0.95f) }
    val lockedAlternativesState = rememberSaveable { mutableStateOf(ArrayList<String>()) }
    val lockedSourceLabelState = rememberSaveable { mutableStateOf("الكاميرا") }

    var vibratedCode by rememberSaveable { mutableStateOf<String?>(null) }
    val isAnalyzingGalleryState = remember { mutableStateOf(false) }

    val cameraExecutor = remember { Executors.newSingleThreadExecutor() }
    val ocrAnalyzer = remember {
        OcrAnalyzer { newState ->
            if (lockedCodeState.value != null || isAnalyzingGalleryState.value) {
                return@OcrAnalyzer
            }
            when (newState) {
                is OcrScanState.Locked -> {
                    lockedCodeState.value = newState.code
                    lockedConfidenceState.floatValue = newState.confidence
                    lockedAlternativesState.value = ArrayList(newState.alternatives)
                    lockedSourceLabelState.value = newState.sourceLabel
                }
                is OcrScanState.Error -> {
                    Toast.makeText(context, newState.message, Toast.LENGTH_SHORT).show()
                    liveScanState = OcrScanState.Scanning()
                }
                is OcrScanState.Scanning -> {
                    liveScanState = newState
                }
            }
        }
    }

    LaunchedEffect(lockedCodeState.value) {
        if (lockedCodeState.value != null) {
            ocrAnalyzer.lockExternalCode()
        }
    }

    val galleryPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri == null) {
            if (lockedCodeState.value == null) {
                ocrAnalyzer.resumeFromGallery()
            }
            return@rememberLauncherForActivityResult
        }

        ocrAnalyzer.pauseForGallery()
        coroutineScope.launch {
            isAnalyzingGalleryState.value = true
            val result = OcrAnalyzer.scanImageUri(context, uri)
            isAnalyzingGalleryState.value = false
            when (result) {
                is OcrScanState.Locked -> {
                    ocrAnalyzer.lockExternalCode()
                    lockedCodeState.value = result.code
                    lockedConfidenceState.floatValue = result.confidence
                    lockedAlternativesState.value = ArrayList(result.alternatives)
                    lockedSourceLabelState.value = result.sourceLabel
                }
                is OcrScanState.Error -> {
                    Toast.makeText(context, result.message, Toast.LENGTH_LONG).show()
                    if (lockedCodeState.value == null) {
                        ocrAnalyzer.resumeFromGallery()
                    }
                }
                is OcrScanState.Scanning -> {
                    if (lockedCodeState.value == null) {
                        ocrAnalyzer.resumeFromGallery()
                    }
                }
            }
        }
    }

    // Camera cleanup never clears extracted code state
    DisposableEffect(Unit) {
        onDispose {
            ocrAnalyzer.close()
            cameraExecutor.shutdown()
        }
    }

    LaunchedEffect(torchEnabled, boundCamera) {
        boundCamera?.cameraControl?.enableTorch(torchEnabled)
    }

    val activeLockedCode = lockedCodeState.value
    val lockedState = remember(
        activeLockedCode,
        lockedConfidenceState.floatValue,
        lockedAlternativesState.value,
        lockedSourceLabelState.value
    ) {
        activeLockedCode?.let { code ->
            OcrScanState.Locked(
                code = code,
                confidence = lockedConfidenceState.floatValue,
                alternatives = lockedAlternativesState.value,
                sourceLabel = lockedSourceLabelState.value
            )
        }
    }

    var autoSubmitted by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(activeLockedCode, autoSubmitOnLock) {
        if (activeLockedCode != null && vibratedCode != activeLockedCode) {
            vibratedCode = activeLockedCode
            if (vibrationEnabled) {
                PermissionHelper.triggerSuccessVibration(context)
            }
        }
        if (activeLockedCode != null && autoSubmitOnLock && !autoSubmitted) {
            autoSubmitted = true
            onCodeLocked(activeLockedCode, lockedConfidenceState.floatValue)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.68f))
            .windowInsetsPadding(WindowInsets.statusBars)
            .windowInsetsPadding(WindowInsets.navigationBars)
            .imePadding()
            .padding(horizontal = 16.dp, vertical = 16.dp),
        contentAlignment = Alignment.Center
    ) {
        if (lockedState != null && !autoSubmitOnLock) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ScannedCodeReviewPanel(
                    initialCode = lockedState.code,
                    confidence = lockedState.confidence,
                    alternatives = lockedState.alternatives,
                    sourceLabel = lockedState.sourceLabel,
                    onSilentLogin = { finalCode ->
                        onSilentLogin(finalCode, lockedState.confidence)
                    },
                    onConnectDirect = { finalCode ->
                        onCodeLocked(finalCode, lockedState.confidence)
                    },
                    onCopyOnly = { finalCode ->
                        CardDispatchCoordinator.saveScannedCardToHistory(
                            context = context,
                            code = finalCode,
                            confidence = lockedState.confidence,
                            submitted = false
                        )
                        CardDispatchCoordinator.copyToClipboard(context, finalCode, showToast = true)
                    },
                    onRescan = {
                        vibratedCode = null
                        lockedCodeState.value = null
                        ocrAnalyzer.reset()
                    }
                )

                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("portal_review_close")
                ) {
                    Text("العودة لصفحة البوابة")
                }
            }
        } else {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 520.dp)
                    .border(1.dp, EmeraldPrimary.copy(alpha = 0.45f), RoundedCornerShape(24.dp)),
                shape = RoundedCornerShape(24.dp),
                color = DeepNavySurface,
                tonalElevation = 10.dp
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Wifi,
                                contentDescription = null,
                                tint = EmeraldPrimary,
                                modifier = Modifier.size(22.dp)
                            )
                            Column {
                                Text(
                                    text = "امسح كرت الواي فاي",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                if (networkName.isNotBlank()) {
                                    Text(
                                        text = networkName,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = CyanSecondary
                                    )
                                }
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (hasCameraPermission) {
                                IconButton(
                                    onClick = { torchEnabled = !torchEnabled },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("portal_scanner_flash_toggle")
                                ) {
                                    Icon(
                                        imageVector = if (torchEnabled) Icons.Default.FlashOn else Icons.Default.FlashOff,
                                        contentDescription = if (torchEnabled) "إطفاء الفلاش" else "تشغيل الفلاش",
                                        tint = if (torchEnabled) AmberWarning else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            IconButton(
                                onClick = onDismiss,
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("portal_scanner_close")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "إخفاء الماسح",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    if (hasCameraPermission) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(250.dp)
                                .clip(RoundedCornerShape(18.dp))
                        ) {
                            CameraScannerViewfinderBox(
                                lifecycleOwner = lifecycleOwner,
                                cameraExecutor = cameraExecutor,
                                ocrAnalyzer = ocrAnalyzer,
                                torchEnabled = torchEnabled,
                                scanState = liveScanState,
                                onBoundCameraChanged = { boundCamera = it },
                                modifier = Modifier.fillMaxSize()
                            )

                            if (isAnalyzingGalleryState.value || (liveScanState as? OcrScanState.Scanning)?.isAnalyzingPhoto == true) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(Color.Black.copy(alpha = 0.6f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        CircularProgressIndicator(
                                            color = EmeraldPrimary,
                                            modifier = Modifier.size(24.dp),
                                            strokeWidth = 3.dp
                                        )
                                        Text(
                                            text = "جاري التحليل الذكي...",
                                            color = Color.White,
                                            style = MaterialTheme.typography.titleSmall
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = ElevatedNavyCard,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(18.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = "امنح صلاحية الكاميرا لمسح الكرت مباشرة، أو اختر صورة الكرت من المعرض",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Color.White
                                )
                                Button(
                                    onClick = onRequestCameraPermission,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = EmeraldPrimary,
                                        contentColor = MidnightBg
                                    )
                                ) {
                                    Text("منح صلاحية الكاميرا", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }

                    OcrLiveStatusBanner(scanState = liveScanState)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val candidate = (liveScanState as? OcrScanState.Scanning)?.candidateCode

                        if (hasCameraPermission) {
                            Button(
                                onClick = {
                                    if (!candidate.isNullOrBlank()) {
                                        ocrAnalyzer.lockExternalCode()
                                        lockedCodeState.value = candidate
                                        lockedConfidenceState.floatValue = 0.92f
                                        lockedAlternativesState.value = ArrayList()
                                        lockedSourceLabelState.value = "التقاط مباشر"
                                    } else {
                                        ocrAnalyzer.requestBurstCapture()
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("portal_scanner_capture"),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = EmeraldPrimary,
                                    contentColor = MidnightBg
                                )
                            ) {
                                Icon(
                                    imageVector = Icons.Default.CameraAlt,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (candidate != null) "مراجعة" else "التقاط ذكي",
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }

                        FilledTonalButton(
                            onClick = {
                                if (!isAnalyzingGalleryState.value) {
                                    ocrAnalyzer.pauseForGallery()
                                    galleryPickerLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                }
                            },
                            enabled = !isAnalyzingGalleryState.value,
                            modifier = Modifier
                                .height(48.dp)
                                .then(if (!hasCameraPermission) Modifier.weight(1f) else Modifier)
                                .testTag("portal_scanner_gallery")
                        ) {
                            Icon(
                                imageVector = Icons.Default.PhotoLibrary,
                                contentDescription = "اختيار صورة من المعرض",
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("المعرض", fontWeight = FontWeight.SemiBold)
                        }

                        OutlinedButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("portal_scanner_dismiss")
                        ) {
                            Text("إغلاق")
                        }
                    }
                }
            }
        }
    }
}
