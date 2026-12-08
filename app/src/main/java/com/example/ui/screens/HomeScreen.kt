package com.example.ui.screens

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.bridge.BridgeFormatters
import com.example.bridge.BridgeTrafficRegistry
import com.example.data.local.KartiSettings
import com.example.service.AutoFillStatus
import com.example.ui.MainUiState
import com.example.ui.components.AnimatedEntrance
import com.example.ui.components.CardBeamQrModal
import com.example.ui.components.GlassCard
import com.example.ui.components.GradientActionTile
import com.example.ui.components.PermissionsHubModal
import com.example.ui.components.PulsingStatusDot
import com.example.ui.components.QuickToolCircleItem
import com.example.ui.components.SuperSharingModal
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.CoralError
import com.example.ui.theme.CyanSecondary
import com.example.ui.theme.DeepNavySurface
import com.example.ui.theme.ElectricBlueEnd
import com.example.ui.theme.EmeraldGradientEnd
import com.example.ui.theme.EmeraldGradientStart
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.GlassBorder
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.MidnightBg
import com.example.ui.theme.PinkNeonEnd
import com.example.ui.theme.PurpleNeonStart
import com.example.ui.theme.SoftEmeraldEnd
import com.example.ui.theme.SoftEmeraldStart
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.utils.AppVersionFormatter
import com.example.utils.QrBeamCodec
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class LiveNetworkSnapshot(
    val isWifiConnected: Boolean = false,
    val hasInternet: Boolean = false
)

@Composable
fun HomeScreen(
    uiState: MainUiState,
    onRequestCameraPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestAllPermissions: () -> Unit = onRequestCameraPermission,
    onOpenOverlaySettings: () -> Unit,
    onOpenAppDetailsSettings: () -> Unit,
    onOpenNotificationListenerSettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenInAppScanner: () -> Unit,
    onOpenPortalWithScanner: () -> Unit,
    onStartOverlayScanner: () -> Unit,
    onToggleFloatingBubble: () -> Unit,
    onCopyCode: (String) -> Unit,
    onOpenCaptivePortal: () -> Unit,
    onOptimizeSignal: () -> Unit = {},
    onNavigateToHistory: () -> Unit = {},
    onNavigateToSettings: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val ownerBridgeState by BridgeTrafficRegistry.ownerState.collectAsStateWithLifecycle()

    var showOverlayBlockedDialog by remember { mutableStateOf(false) }
    var showPermissionsHubModal by remember { mutableStateOf(false) }
    var beamShareTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    var showSuperSharingModal by remember { mutableStateOf(false) }
    var netSnapshot by remember { mutableStateOf(readLiveNetworkSnapshot(context)) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        netSnapshot = readLiveNetworkSnapshot(context)
    }

    LaunchedEffect(Unit) {
        while (true) {
            netSnapshot = readLiveNetworkSnapshot(context)
            delay(4_000L)
        }
    }

    if (showSuperSharingModal) {
        SuperSharingModal(
            onDismiss = { showSuperSharingModal = false }
        )
    }

    if (showPermissionsHubModal) {
        PermissionsHubModal(
            permissions = uiState.permissions,
            hasAttemptedOverlayGrant = uiState.hasAttemptedOverlayGrant,
            onGrantAllPermissions = onRequestAllPermissions,
            onRequestCameraPermission = onRequestCameraPermission,
            onRequestNotificationPermission = onRequestNotificationPermission,
            onOpenOverlaySettings = onOpenOverlaySettings,
            onOpenAccessibilitySettings = onOpenAccessibilitySettings,
            onOpenNotificationListenerSettings = onOpenNotificationListenerSettings,
            onOpenAppDetailsSettings = onOpenAppDetailsSettings,
            onOpenPortalWithScanner = {
                showPermissionsHubModal = false
                onOpenPortalWithScanner()
            },
            onOpenCaptivePortal = {
                showPermissionsHubModal = false
                onOpenCaptivePortal()
            },
            onShowOverlayBlockedDialog = {
                showPermissionsHubModal = false
                showOverlayBlockedDialog = true
            },
            onDismiss = { showPermissionsHubModal = false }
        )
    }

    beamShareTarget?.let { (shareCode, shareNet) ->
        CardBeamQrModal(
            code = shareCode,
            networkName = shareNet,
            onCopyCode = { onCopyCode(it) },
            onShareText = { c, n -> QrBeamCodec.shareCardAsText(context, c, n) },
            onDismiss = { beamShareTarget = null }
        )
    }

    if (showOverlayBlockedDialog) {
        OverlayBlockedDialog(
            overlaySupported = uiState.permissions.overlaySupported,
            onOpenAppDetails = {
                showOverlayBlockedDialog = false
                onOpenAppDetailsSettings()
            },
            onRetryOverlaySettings = {
                showOverlayBlockedDialog = false
                onOpenOverlaySettings()
            },
            onUseDirectPortalScanner = {
                showOverlayBlockedDialog = false
                onOpenPortalWithScanner()
            },
            onDismiss = { showOverlayBlockedDialog = false }
        )
    }

    val core4GrantedCount = remember(uiState.permissions) {
        listOf(
            uiState.permissions.cameraGranted,
            uiState.permissions.overlayGranted || !uiState.permissions.overlaySupported,
            uiState.permissions.accessibilityGranted,
            uiState.permissions.notificationsGranted
        ).count { it }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.statusBars),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // [القسم 1 — الهيدر الرئيسي (Hero Header)]
            item {
                AnimatedEntrance(delayMillis = 0) {
                    CompactHeroHeader(
                        detectedNetwork = uiState.detectedNetwork,
                        isNetworkConnected = netSnapshot.isWifiConnected || netSnapshot.hasInternet,
                        isBubbleRunning = uiState.isBubbleRunning
                    )
                }
            }

            // [القسم 2 — الأزرار الرئيسية السريعة (2x2 Quick Actions Grid)]
            item {
                AnimatedEntrance(delayMillis = 60) {
                    QuickActions2x2Grid(
                        onScanCardClick = {
                            if (!uiState.permissions.cameraGranted) {
                                onRequestCameraPermission()
                            } else {
                                onOpenInAppScanner()
                            }
                        },
                        onSuperBridgeClick = { showSuperSharingModal = true },
                        onOptimizeSignalClick = onOptimizeSignal,
                        onShareCardClick = {
                            val codeToShare = uiState.pendingCode?.takeIf { it.isNotBlank() }
                                ?: uiState.settings.lastBalanceCode.takeIf { it.isNotBlank() }
                                ?: uiState.cardHistory.firstOrNull()?.cardCode.orEmpty()
                            val netToShare = uiState.settings.lastBalanceNetwork
                                .ifBlank { uiState.detectedNetwork }
                            if (codeToShare.isNotBlank()) {
                                beamShareTarget = codeToShare to netToShare
                            } else {
                                Toast.makeText(
                                    context,
                                    "امسح كرتاً أولاً لمشاركته بالـ QR",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    )
                }
            }

            // [القسم 3 — أدوات سريعة (Quick Tools Bar)]
            item {
                AnimatedEntrance(delayMillis = 120) {
                    QuickToolsHorizontalBar(
                        isBubbleRunning = uiState.isBubbleRunning,
                        onToggleBubble = {
                            if (!uiState.isBubbleRunning &&
                                !uiState.permissions.overlayGranted &&
                                (uiState.hasAttemptedOverlayGrant || !uiState.permissions.overlaySupported)
                            ) {
                                showOverlayBlockedDialog = true
                            } else {
                                onToggleFloatingBubble()
                            }
                        },
                        onOpenPortalWithScanner = onOpenPortalWithScanner,
                        onOpenOverlayScanner = {
                            when {
                                !uiState.permissions.cameraGranted -> onRequestCameraPermission()
                                !uiState.permissions.overlayGranted -> {
                                    if (uiState.hasAttemptedOverlayGrant || !uiState.permissions.overlaySupported) {
                                        showOverlayBlockedDialog = true
                                    } else {
                                        onOpenOverlaySettings()
                                    }
                                }
                                else -> onStartOverlayScanner()
                            }
                        },
                        onNavigateToHistory = onNavigateToHistory,
                        onNavigateToSettings = onNavigateToSettings
                    )
                }
            }

            // [القسم 4 — حالة السريعة (Status Dashboard)]
            item {
                AnimatedEntrance(delayMillis = 180) {
                    StatusDashboardCard(
                        hasInternet = netSnapshot.hasInternet,
                        isWifiConnected = netSnapshot.isWifiConnected,
                        detectedNetwork = uiState.detectedNetwork,
                        settings = uiState.settings,
                        isBridgeRunning = ownerBridgeState.isRunning,
                        activeBridgePeers = ownerBridgeState.activePeerCount,
                        bridgeTotalBytes = ownerBridgeState.totalBytesShared,
                        onOpenBridge = { showSuperSharingModal = true },
                        onShareBeam = { c, n -> beamShareTarget = c to n }
                    )
                }
            }

            // Active Auto-Fill / Pending Code Dispatch Card (preserved seamlessly)
            item {
                val status = uiState.autoFillStatus
                val code = uiState.pendingCode
                AnimatedVisibility(visible = status !is AutoFillStatus.Idle || code != null) {
                    DispatchStatusCard(
                        status = status,
                        pendingCode = code,
                        onCopy = { c -> onCopyCode(c) },
                        onOpenPortal = onOpenCaptivePortal,
                        onShareBeam = { c -> beamShareTarget = c to uiState.detectedNetwork },
                        onEnableAccessibility = onOpenAccessibilitySettings
                    )
                }
            }

            // [القسم 5 — إدارة الصلاحيات (Permissions Hub — زر واحد)]
            item {
                AnimatedEntrance(delayMillis = 240) {
                    PermissionsHubEntryButton(
                        grantedCount = core4GrantedCount,
                        totalCount = 4,
                        onClick = { showPermissionsHubModal = true }
                    )
                }
            }

            // [تذييل الصفحة — Version & Developer Credit]
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp, bottom = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    val appVersionLabel = remember {
                        AppVersionFormatter.formattedAppVersionLabel(BuildConfig.VERSION_NAME)
                    }
                    Text(
                        text = appVersionLabel,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Normal,
                        color = TextMuted,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.testTag("home_app_version")
                    )
                    Text(
                        text = "المطور: قميشي فخم",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Normal,
                        color = TextMuted,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}

@Composable
private fun CompactHeroHeader(
    detectedNetwork: String,
    isNetworkConnected: Boolean,
    isBubbleRunning: Boolean
) {
    val isConnected = isNetworkConnected || detectedNetwork.isNotBlank()
    val statusColor = if (isConnected) EmeraldPrimary else CoralError
    val statusText = when {
        detectedNetwork.isNotBlank() && isNetworkConnected -> "متصل بـ $detectedNetwork"
        detectedNetwork.isNotBlank() -> "آخر شبكة: $detectedNetwork"
        isNetworkConnected -> "متصل بالشبكة"
        else -> "غير متصل"
    }

    GlassCard(
        cornerRadius = 16.dp,
        borderColor = EmeraldPrimary.copy(alpha = 0.28f)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Neon Glowing App Logo
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .shadow(
                            elevation = 12.dp,
                            shape = CircleShape,
                            ambientColor = EmeraldPrimary.copy(alpha = 0.55f),
                            spotColor = CyanSecondary.copy(alpha = 0.55f)
                        )
                        .clip(CircleShape)
                        .background(
                            Brush.linearGradient(
                                colors = listOf(EmeraldGradientStart, CyanSecondary)
                            )
                        )
                        .border(1.5.dp, Color.White.copy(alpha = 0.35f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Wifi,
                        contentDescription = "شعار كرتي",
                        tint = MidnightBg,
                        modifier = Modifier.size(26.dp)
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "كرتي — ماسح كروت الواي فاي",
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "قراءة فورية بدون إنترنت + ملء تلقائي لبوابات مايكروتك",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = TextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Network Status Pill + Optional Floating Active Chip
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = statusColor.copy(alpha = 0.14f),
                    modifier = Modifier.border(
                        width = 1.dp,
                        color = statusColor.copy(alpha = 0.35f),
                        shape = RoundedCornerShape(50)
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        PulsingStatusDot(
                            color = statusColor,
                            isPulsing = isConnected,
                            size = 7.dp
                        )
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = statusColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (isBubbleRunning) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = CyanSecondary.copy(alpha = 0.16f),
                        modifier = Modifier.border(
                            width = 1.dp,
                            color = CyanSecondary.copy(alpha = 0.35f),
                            shape = RoundedCornerShape(50)
                        )
                    ) {
                        Text(
                            text = "العائمة نشطة",
                            style = MaterialTheme.typography.labelSmall,
                            color = CyanSecondary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickActions2x2Grid(
    onScanCardClick: () -> Unit,
    onSuperBridgeClick: () -> Unit,
    onOptimizeSignalClick: () -> Unit,
    onShareCardClick: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Row 1: Primary Scan + Super Bridge
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            GradientActionTile(
                title = "مسح كرت الآن 📸",
                subtitle = "قراءة فورية بالكاميرا",
                icon = Icons.Default.QrCodeScanner,
                gradientColors = listOf(EmeraldGradientStart, EmeraldGradientEnd),
                glowColor = EmeraldPrimary.copy(alpha = 0.55f),
                contentColor = MidnightBg,
                testTag = "scan_card_button",
                isFeatured = true,
                onClick = onScanCardClick,
                modifier = Modifier.weight(1.08f)
            )

            GradientActionTile(
                title = "بث إنترنت 🚀",
                subtitle = "جسر المشاركة الخارق",
                icon = Icons.Default.WifiTethering,
                gradientColors = listOf(CyanSecondary, ElectricBlueEnd),
                glowColor = CyanSecondary.copy(alpha = 0.45f),
                contentColor = TextPrimary,
                testTag = "open_super_bridge_button",
                onClick = onSuperBridgeClick,
                modifier = Modifier.weight(1f)
            )
        }

        // Row 2: Signal Optimizer + Share Card
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            GradientActionTile(
                title = "تحسين الاتصال 📶",
                subtitle = "قناص الإشارة الأقوى",
                icon = Icons.Default.NetworkCheck,
                gradientColors = listOf(SoftEmeraldStart, SoftEmeraldEnd),
                glowColor = SoftEmeraldEnd.copy(alpha = 0.40f),
                contentColor = MidnightBg,
                testTag = "optimize_signal_button",
                onClick = onOptimizeSignalClick,
                modifier = Modifier.weight(1f)
            )

            GradientActionTile(
                title = "مشاركة كرت 🔗",
                subtitle = "إرسال كود بالـ QR",
                icon = Icons.Default.Share,
                gradientColors = listOf(PurpleNeonStart, PinkNeonEnd),
                glowColor = PinkNeonEnd.copy(alpha = 0.42f),
                contentColor = TextPrimary,
                testTag = "quick_share_card_button",
                onClick = onShareCardClick,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun QuickToolsHorizontalBar(
    isBubbleRunning: Boolean,
    onToggleBubble: () -> Unit,
    onOpenPortalWithScanner: () -> Unit,
    onOpenOverlayScanner: () -> Unit,
    onNavigateToHistory: () -> Unit,
    onNavigateToSettings: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "أدوات سريعة",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = TextSecondary
        )
        GlassCard(cornerRadius = 16.dp) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.Top
            ) {
                QuickToolCircleItem(
                    label = if (isBubbleRunning) "إخفاء العائمة 👁️" else "الإظهار العائم 👁️",
                    icon = if (isBubbleRunning) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                    accentColor = if (isBubbleRunning) AmberWarning else EmeraldPrimary,
                    isActive = isBubbleRunning,
                    testTag = "toggle_bubble_button",
                    onClick = onToggleBubble
                )

                QuickToolCircleItem(
                    label = "فتح البوابة 🌐",
                    icon = Icons.Default.Language,
                    accentColor = CyanSecondary,
                    testTag = "launch_portal_scanner_button",
                    onClick = onOpenPortalWithScanner
                )

                QuickToolCircleItem(
                    label = "الكاميرا العائمة 📷",
                    icon = Icons.Default.CameraAlt,
                    accentColor = SoftEmeraldEnd,
                    testTag = "launch_overlay_scanner_button",
                    onClick = onOpenOverlayScanner
                )

                QuickToolCircleItem(
                    label = "السجل 📋",
                    icon = Icons.Default.History,
                    accentColor = PurpleNeonStart,
                    testTag = "quick_tool_history",
                    onClick = onNavigateToHistory
                )

                QuickToolCircleItem(
                    label = "الإعدادات ⚙️",
                    icon = Icons.Default.Settings,
                    accentColor = TextSecondary,
                    testTag = "quick_tool_settings",
                    onClick = onNavigateToSettings
                )
            }
        }
    }
}

@Composable
private fun StatusDashboardCard(
    hasInternet: Boolean,
    isWifiConnected: Boolean,
    detectedNetwork: String,
    settings: KartiSettings,
    isBridgeRunning: Boolean,
    activeBridgePeers: Int,
    bridgeTotalBytes: Long,
    onOpenBridge: () -> Unit,
    onShareBeam: (String, String) -> Unit
) {
    val internetColor = when {
        hasInternet -> EmeraldPrimary
        isWifiConnected -> AmberWarning
        else -> CoralError
    }
    val internetLabel = when {
        hasInternet -> "متصل بالإنترنت"
        isWifiConnected -> "متصل بالواي فاي (بانتظار البوابة)"
        else -> "غير متصل"
    }

    val hasBalance = settings.lastBalanceText.isNotBlank() || settings.lastTimeLeftText.isNotBlank()
    val balanceProgress = remember(settings.lastBalanceText, settings.lastTimeLeftText) {
        estimateBalanceProgress(settings.lastBalanceText, settings.lastTimeLeftText)
    }
    val formattedUpdatedAt = remember(settings.lastBalanceUpdatedAt) {
        if (settings.lastBalanceUpdatedAt > 0L) {
            SimpleDateFormat("hh:mm a • dd/MM", Locale.forLanguageTag("ar"))
                .format(Date(settings.lastBalanceUpdatedAt))
        } else {
            ""
        }
    }

    GlassCard(
        cornerRadius = 16.dp,
        borderColor = GlassBorder,
        modifier = Modifier.testTag("home_status_dashboard")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Row 1: Internet Status
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(internetColor.copy(alpha = 0.16f))
                            .border(1.dp, internetColor.copy(alpha = 0.35f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (hasInternet || isWifiConnected) Icons.Default.Wifi else Icons.Default.WifiOff,
                            contentDescription = null,
                            tint = internetColor,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Column {
                        Text(
                            text = "حالة الإنترنت",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary
                        )
                        Text(
                            text = internetLabel,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = internetColor
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    PulsingStatusDot(
                        color = internetColor,
                        isPulsing = hasInternet || isWifiConnected,
                        size = 8.dp
                    )
                    if (detectedNetwork.isNotBlank()) {
                        Text(
                            text = detectedNetwork,
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 120.dp)
                        )
                    }
                }
            }

            // Row 2: Active Super Bridge Devices (shown when sharing is active)
            if (isBridgeRunning) {
                Surface(
                    onClick = onOpenBridge,
                    shape = RoundedCornerShape(12.dp),
                    color = CyanSecondary.copy(alpha = 0.12f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, CyanSecondary.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.WifiTethering,
                                contentDescription = null,
                                tint = CyanSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "الأجهزة المتصلة بالبث: $activeBridgePeers",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = CyanSecondary
                            )
                        }
                        Text(
                            text = BridgeFormatters.formatBytes(bridgeTotalBytes),
                            style = MaterialTheme.typography.labelSmall,
                            color = TextPrimary
                        )
                    }
                }
            }

            // Row 3: Extracted Card Balance + Progress Bar (shown if scanned)
            if (hasBalance) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MidnightBg.copy(alpha = 0.55f))
                        .border(1.dp, EmeraldPrimary.copy(alpha = 0.28f), RoundedCornerShape(12.dp))
                        .padding(12.dp)
                        .testTag("home_last_balance_card"),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            if (settings.lastBalanceText.isNotBlank()) {
                                Text(
                                    text = "📦 الرصيد الحالي: ${settings.lastBalanceText}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = EmeraldPrimary
                                )
                            }
                            if (settings.lastTimeLeftText.isNotBlank()) {
                                Text(
                                    text = "⏳ الصلاحية: ${settings.lastTimeLeftText}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = CyanSecondary
                                )
                            }
                        }

                        if (settings.lastBalanceCode.isNotBlank()) {
                            IconButton(
                                onClick = {
                                    onShareBeam(settings.lastBalanceCode, settings.lastBalanceNetwork)
                                },
                                modifier = Modifier
                                    .size(44.dp)
                                    .testTag("home_balance_share_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.QrCode2,
                                    contentDescription = "مشاركة الكرت",
                                    tint = CyanSecondary
                                )
                            }
                        }
                    }

                    // Gradient Progress Bar
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(7.dp)
                            .clip(RoundedCornerShape(50))
                            .background(Color.White.copy(alpha = 0.10f))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(balanceProgress)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(50))
                                .background(
                                    Brush.horizontalGradient(
                                        listOf(EmeraldGradientStart, EmeraldGradientEnd)
                                    )
                                )
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (settings.lastBalanceCode.isNotBlank()) {
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Text(
                                    text = settings.lastBalanceCode,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TextSecondary
                                )
                            }
                        }
                        if (formattedUpdatedAt.isNotBlank()) {
                            Text(
                                text = formattedUpdatedAt,
                                style = MaterialTheme.typography.labelSmall,
                                color = TextMuted
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionsHubEntryButton(
    grantedCount: Int,
    totalCount: Int,
    onClick: () -> Unit
) {
    val allGranted = grantedCount >= totalCount
    val badgeColor = if (allGranted) EmeraldPrimary else AmberWarning
    val badgeText = if (allGranted) "$grantedCount/$totalCount مفعلة ✅" else "$grantedCount/$totalCount ⚠️"

    GlassCard(
        cornerRadius = 14.dp,
        borderColor = badgeColor.copy(alpha = 0.38f),
        onClick = onClick,
        modifier = Modifier.testTag("open_permissions_hub_button")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(60.dp)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.linearGradient(
                                listOf(
                                    badgeColor.copy(alpha = 0.26f),
                                    CyanSecondary.copy(alpha = 0.16f)
                                )
                            )
                        )
                        .border(1.dp, badgeColor.copy(alpha = 0.40f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.AdminPanelSettings,
                        contentDescription = null,
                        tint = badgeColor,
                        modifier = Modifier.size(20.dp)
                    )
                }

                Text(
                    text = "الصلاحيات والإعدادات",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = badgeColor.copy(alpha = 0.16f),
                    modifier = Modifier.border(
                        width = 1.dp,
                        color = badgeColor.copy(alpha = 0.38f),
                        shape = RoundedCornerShape(50)
                    )
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = badgeColor,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    contentDescription = "فتح الصلاحيات",
                    tint = TextSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun DispatchStatusCard(
    status: AutoFillStatus,
    pendingCode: String?,
    onCopy: (String) -> Unit,
    onOpenPortal: () -> Unit,
    onShareBeam: (String) -> Unit,
    onEnableAccessibility: () -> Unit
) {
    val activeCode = when (status) {
        is AutoFillStatus.Pending -> status.code
        is AutoFillStatus.FilledAndSubmitted -> status.code
        is AutoFillStatus.FilledOnly -> status.code
        is AutoFillStatus.PortalNotFound -> status.code
        is AutoFillStatus.AccessibilityDisabled -> status.code
        AutoFillStatus.Idle -> pendingCode
    } ?: return

    val isSuccess = status is AutoFillStatus.FilledAndSubmitted
    val accent = if (isSuccess) EmeraldPrimary else AmberWarning

    GlassCard(
        cornerRadius = 16.dp,
        borderColor = accent.copy(alpha = 0.45f)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = if (isSuccess) Icons.Default.Wifi else Icons.Default.WarningAmber,
                    contentDescription = null,
                    tint = accent
                )
                Text(
                    text = when (status) {
                        is AutoFillStatus.FilledAndSubmitted -> "تمت تعبئة الكود وتسجيل الدخول تلقائياً"
                        is AutoFillStatus.FilledOnly -> "تم إدخال الكود في الحقل — اضغط دخول من البوابة"
                        is AutoFillStatus.PortalNotFound -> "الكود منسوخ — افتح صفحة تسجيل الدخول لإدخاله"
                        is AutoFillStatus.AccessibilityDisabled -> "إمكانية الوصول معطلة — تم نسخ الكود للحافظة"
                        else -> "كود جاهز للإدخال التلقائي"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = accent
                )
            }

            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(
                    text = activeCode,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 22.sp,
                    letterSpacing = 2.sp,
                    color = TextPrimary
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { onCopy(activeCode) },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("status_copy_button"),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = EmeraldPrimary,
                        contentColor = MidnightBg
                    )
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("نسخ الكود", fontWeight = FontWeight.Bold)
                }

                FilledTonalButton(
                    onClick = onOpenPortal,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("status_open_portal_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.OpenInBrowser, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("فتح البوابة")
                }
            }

            FilledTonalButton(
                onClick = { onShareBeam(activeCode) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("status_share_beam_button"),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.QrCode2,
                    contentDescription = null,
                    tint = CyanSecondary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("مشاركة الكرت 🔗", fontWeight = FontWeight.SemiBold)
            }

            if (status is AutoFillStatus.AccessibilityDisabled) {
                OutlinedButton(
                    onClick = onEnableAccessibility,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("تفعيل التعبئة التلقائية من الإعدادات")
                }
            }
        }
    }
}

@Composable
private fun OverlayBlockedDialog(
    overlaySupported: Boolean,
    onOpenAppDetails: () -> Unit,
    onRetryOverlaySettings: () -> Unit,
    onUseDirectPortalScanner: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = DeepNavySurface,
        titleContentColor = TextPrimary,
        textContentColor = TextSecondary,
        title = {
            Text(
                text = if (overlaySupported) "تفعيل الإعدادات المقيدة للظهور" else "الظهور العائم غير مدعوم",
                style = MaterialTheme.typography.titleMedium
            )
        },
        text = {
            Text(
                text = if (overlaySupported) {
                    "إذا كان مفتاح «الظهور فوق التطبيقات» ينطفئ تلقائياً في الإعدادات، افتح «معلومات التطبيق» ← الثلاث نقاط (⋮) ← «السماح بالإعدادات المقيدة»، أو افتح البوابة والمسح مباشرة دون الحاجة للأيقونة العائمة."
                } else {
                    "هذا الجهاز يمنع نوافذ الظهور فوق التطبيقات. يمكنك فتح البوابة والمسح مباشرة بكامل المزايا."
                },
                style = MaterialTheme.typography.bodyMedium
            )
        },
        confirmButton = {
            Button(
                onClick = onUseDirectPortalScanner,
                colors = ButtonDefaults.buttonColors(
                    containerColor = EmeraldPrimary,
                    contentColor = MidnightBg
                ),
                modifier = Modifier
                    .height(48.dp)
                    .testTag("dialog_open_portal_scanner_button")
            ) {
                Text("فتح البوابة والمسح الآن", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(
                    onClick = onOpenAppDetails,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("dialog_open_app_details_button")
                ) {
                    Text("معلومات التطبيق", color = AmberWarning)
                }
                if (overlaySupported) {
                    TextButton(
                        onClick = onRetryOverlaySettings,
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("dialog_retry_overlay_button")
                    ) {
                        Text("الإعدادات", color = CyanSecondary)
                    }
                }
            }
        }
    )
}

private fun readLiveNetworkSnapshot(context: Context): LiveNetworkSnapshot {
    return runCatching {
        val cm = context.applicationContext
            .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return LiveNetworkSnapshot()
        @Suppress("DEPRECATION")
        val networks = cm.allNetworks
        var wifiConnected = false
        var internetValidated = false
        for (net in networks) {
            val caps = cm.getNetworkCapabilities(net) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                wifiConnected = true
            }
            if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            ) {
                internetValidated = true
            }
        }
        LiveNetworkSnapshot(
            isWifiConnected = wifiConnected,
            hasInternet = internetValidated
        )
    }.getOrDefault(LiveNetworkSnapshot())
}

private fun estimateBalanceProgress(balanceText: String, timeLeftText: String): Float {
    val percentMatch = Regex("""(\d{1,3})\s*%""").find(balanceText)
        ?: Regex("""(\d{1,3})\s*%""").find(timeLeftText)
    if (percentMatch != null) {
        val pct = percentMatch.groupValues[1].toFloatOrNull()
        if (pct != null && pct in 0f..100f) {
            return (pct / 100f).coerceIn(0.08f, 1f)
        }
    }
    val ratioMatch = Regex("""(\d+(?:\.\d+)?)\s*/\s*(\d+(?:\.\d+)?)""").find(balanceText)
    if (ratioMatch != null) {
        val num = ratioMatch.groupValues[1].toFloatOrNull() ?: 0f
        val den = ratioMatch.groupValues[2].toFloatOrNull() ?: 0f
        if (den > 0f) {
            return (num / den).coerceIn(0.08f, 1f)
        }
    }
    return 0.68f
}
