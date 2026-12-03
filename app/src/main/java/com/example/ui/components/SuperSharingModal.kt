package com.example.ui.components

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.VpnLock
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.bridge.BridgeDiscoveryBeacon
import com.example.bridge.BridgeFormatters
import com.example.bridge.BridgeOwnerUiState
import com.example.bridge.BridgeTab
import com.example.bridge.BridgeTrafficRegistry
import com.example.bridge.BridgeVpnService
import com.example.bridge.ConnectedPeerStats
import com.example.bridge.DEFAULT_DNS_PORT
import com.example.bridge.DEFAULT_PORTAL_PORT
import com.example.bridge.DEFAULT_PROXY_PORT
import com.example.bridge.DEFAULT_SOCKS_PORT
import com.example.bridge.HotspotNetworkDetector
import com.example.bridge.SuperSharingService
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.CoralError
import com.example.ui.theme.CyanSecondary
import com.example.ui.theme.DeepNavySurface
import com.example.ui.theme.ElevatedNavyCard
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.MidnightBg
import com.example.utils.QrBeamCodec
import com.example.utils.QrMatrixData
import kotlinx.coroutines.launch
import kotlin.math.ceil

/**
 * Unified Modal for Super Sharing Bridge (No Root):
 * - Owner Tab: Start/Stop Proxy + Magic Portal, QR Code, Live Smart Control Dashboard
 *   (connected peer list, speed, data usage, disconnect button, quota/speed limits, password).
 * - Friend Tab: Auto-discovers nearby Owner bridge & activates non-root VpnService for all apps.
 */
@Composable
fun SuperSharingModal(
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ownerState by BridgeTrafficRegistry.ownerState.collectAsStateWithLifecycle()
    val friendState by BridgeTrafficRegistry.friendState.collectAsStateWithLifecycle()

    var selectedTab by remember {
        mutableStateOf(
            if (friendState.isVpnConnected) BridgeTab.FRIEND else BridgeTab.OWNER
        )
    }
    var showHotspotPrompt by remember { mutableStateOf(false) }

    fun refreshOwnerHotspotState() {
        val active = HotspotNetworkDetector.isHotspotActive(context)
        val ip = HotspotNetworkDetector.resolveHotspotIp(context)
        BridgeTrafficRegistry.updateHotspotSnapshot(active, ip)
    }

    fun startOwnerBridgeService() {
        showHotspotPrompt = false
        val intent = Intent(context, SuperSharingService::class.java)
        runCatching {
            ContextCompat.startForegroundService(context, intent)
        }.onFailure {
            Toast.makeText(context, "تعذر تشغيل خدمة الجسر", Toast.LENGTH_SHORT).show()
        }
    }

    fun stopOwnerBridgeService() {
        val intent = Intent(context, SuperSharingService::class.java).apply {
            action = SuperSharingService.ACTION_STOP
        }
        runCatching { context.startService(intent) }
            .onFailure { context.stopService(Intent(context, SuperSharingService::class.java)) }
    }

    fun scanForNearbyBridge() {
        BridgeTrafficRegistry.updateFriendState {
            it.copy(isScanning = true, errorMessage = "", statusMessage = "جاري البحث عن جسر كرتي على شبكة الواي فاي...")
        }
        scope.launch {
            val found = BridgeDiscoveryBeacon.discoverNearbyBridge(context)
            BridgeTrafficRegistry.updateFriendState { cur ->
                if (found != null) {
                    cur.copy(
                        isScanning = false,
                        discoveredBridge = found,
                        manualHost = found.hostIp,
                        manualProxyPort = found.proxyPort,
                        manualSocksPort = found.socksPort,
                        statusMessage = "تم العثور على مشاركة من: ${found.ownerName}",
                        errorMessage = ""
                    )
                } else {
                    cur.copy(
                        isScanning = false,
                        discoveredBridge = null,
                        statusMessage = "لم يتم رصد جسر تلقائياً — تأكد من الاتصال بنقطة اتصال صديقك أو أدخل العنوان يدوياً."
                    )
                }
            }
        }
    }

    var pendingVpnLaunchParams by remember { mutableStateOf<BridgeConnectParams?>(null) }

    fun launchFriendVpnService(params: BridgeConnectParams) {
        BridgeTrafficRegistry.updateFriendState {
            it.copy(isVpnConnecting = true, errorMessage = "")
        }
        scope.launch {
            if (params.password.isNotBlank()) {
                val ok = BridgeDiscoveryBeacon.authenticateWithBridge(
                    hostIp = params.hostIp,
                    portalPort = params.portalPort,
                    password = params.password
                )
                if (!ok) {
                    BridgeTrafficRegistry.updateFriendState {
                        it.copy(
                            isVpnConnecting = false,
                            errorMessage = "❌ كلمة المرور غير صحيحة، تأكد منها من صديقك."
                        )
                    }
                    return@launch
                }
            }
            val vpnIntent = Intent(context, BridgeVpnService::class.java).apply {
                putExtra(BridgeVpnService.EXTRA_HOST_IP, params.hostIp)
                putExtra(BridgeVpnService.EXTRA_PROXY_PORT, params.proxyPort)
                putExtra(BridgeVpnService.EXTRA_SOCKS_PORT, params.socksPort)
                putExtra(BridgeVpnService.EXTRA_DNS_PORT, params.dnsPort)
                putExtra(BridgeVpnService.EXTRA_PASSWORD, params.password)
            }
            runCatching {
                ContextCompat.startForegroundService(context, vpnIntent)
            }.onFailure {
                BridgeTrafficRegistry.updateFriendState {
                    it.copy(
                        isVpnConnecting = false,
                        errorMessage = "تعذر تشغيل جسر الـ VPN على هذا الجهاز."
                    )
                }
            }
        }
    }

    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val params = pendingVpnLaunchParams
        pendingVpnLaunchParams = null
        if (result.resultCode == Activity.RESULT_OK && params != null) {
            launchFriendVpnService(params)
        } else {
            BridgeTrafficRegistry.updateFriendState {
                it.copy(
                    isVpnConnecting = false,
                    errorMessage = "يرجى الموافقة على صلاحية الـ VPN لتمرير جميع التطبيقات عبر الجسر."
                )
            }
        }
    }

    fun requestAndConnectFriendVpn(params: BridgeConnectParams) {
        val prepareIntent = runCatching { VpnService.prepare(context) }.getOrNull()
        if (prepareIntent != null) {
            pendingVpnLaunchParams = params
            vpnPermissionLauncher.launch(prepareIntent)
        } else {
            launchFriendVpnService(params)
        }
    }

    fun stopFriendVpnService() {
        val intent = Intent(context, BridgeVpnService::class.java).apply {
            action = BridgeVpnService.ACTION_STOP
        }
        runCatching { context.startService(intent) }
            .onFailure { context.stopService(Intent(context, BridgeVpnService::class.java)) }
    }

    LaunchedEffect(Unit) {
        refreshOwnerHotspotState()
        if (!ownerState.isRunning) {
            scanForNearbyBridge()
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 16.dp),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 520.dp)
                        .heightIn(max = 720.dp)
                        .border(1.5.dp, EmeraldPrimary.copy(alpha = 0.55f), RoundedCornerShape(26.dp))
                        .testTag("super_sharing_modal"),
                    shape = RoundedCornerShape(26.dp),
                    color = DeepNavySurface,
                    tonalElevation = 14.dp,
                    shadowElevation = 18.dp
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        // Header
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp, vertical = 14.dp),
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
                                        .size(40.dp)
                                        .clip(CircleShape)
                                        .background(EmeraldPrimary.copy(alpha = 0.16f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.WifiTethering,
                                        contentDescription = null,
                                        tint = EmeraldPrimary,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                                Column {
                                    Text(
                                        text = "جسر مشاركة الإنترنت الخارق 🚀",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "تجاوز حظر الشبكات بدون روت (Proxy + VPN)",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = CyanSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            IconButton(
                                onClick = onDismiss,
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("bridge_close_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "إغلاق جسر المشاركة",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        // Tabs: Owner vs Friend
                        TabRow(
                            selectedTabIndex = if (selectedTab == BridgeTab.OWNER) 0 else 1,
                            containerColor = MidnightBg.copy(alpha = 0.55f),
                            contentColor = EmeraldPrimary
                        ) {
                            Tab(
                                selected = selectedTab == BridgeTab.OWNER,
                                onClick = {
                                    selectedTab = BridgeTab.OWNER
                                    refreshOwnerHotspotState()
                                },
                                modifier = Modifier.testTag("bridge_tab_owner"),
                                text = {
                                    Text(
                                        text = "بث للأصدقاء (المُشارك)",
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            )
                            Tab(
                                selected = selectedTab == BridgeTab.FRIEND,
                                onClick = {
                                    selectedTab = BridgeTab.FRIEND
                                    if (!friendState.isVpnConnected && !friendState.isScanning) {
                                        scanForNearbyBridge()
                                    }
                                },
                                modifier = Modifier.testTag("bridge_tab_friend"),
                                text = {
                                    Text(
                                        text = "استقبال (الصديق)",
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            )
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            if (selectedTab == BridgeTab.OWNER) {
                                OwnerBridgeContent(
                                    ownerState = ownerState,
                                    showHotspotPrompt = showHotspotPrompt,
                                    onStartClick = {
                                        refreshOwnerHotspotState()
                                        if (!HotspotNetworkDetector.isHotspotActive(context)) {
                                            showHotspotPrompt = true
                                        } else {
                                            startOwnerBridgeService()
                                        }
                                    },
                                    onForceStartAnyway = { startOwnerBridgeService() },
                                    onOpenHotspotSettings = { HotspotNetworkDetector.openHotspotSettings(context) },
                                    onStopClick = { stopOwnerBridgeService() },
                                    onCopyText = { txt, label -> copyBridgeText(context, txt, label) },
                                    onUpdatePassword = { enabled, pwd ->
                                        BridgeTrafficRegistry.setPasswordProtection(enabled, pwd)
                                    },
                                    onSelectDefaultQuota = { q ->
                                        BridgeTrafficRegistry.setDefaultQuotaBytes(q)
                                    },
                                    onSelectDefaultSpeed = { s ->
                                        BridgeTrafficRegistry.setDefaultSpeedLimitBps(s)
                                    },
                                    onDisconnectPeer = { ip -> BridgeTrafficRegistry.disconnectPeer(ip) },
                                    onAllowPeer = { ip -> BridgeTrafficRegistry.allowPeerAgain(ip) }
                                )
                            } else {
                                FriendBridgeContent(
                                    friendState = friendState,
                                    onRescan = { scanForNearbyBridge() },
                                    onConnectVpn = { host, httpPort, socksPort, dnsPort, portalPort, pwd ->
                                        requestAndConnectFriendVpn(
                                            BridgeConnectParams(
                                                hostIp = host,
                                                proxyPort = httpPort,
                                                socksPort = socksPort,
                                                dnsPort = dnsPort,
                                                portalPort = portalPort,
                                                password = pwd
                                            )
                                        )
                                    },
                                    onStopVpn = { stopFriendVpnService() },
                                    onPasswordChange = { newPwd ->
                                        BridgeTrafficRegistry.updateFriendState { it.copy(enteredPassword = newPwd) }
                                    },
                                    onManualHostChange = { h ->
                                        BridgeTrafficRegistry.updateFriendState { it.copy(manualHost = h) }
                                    },
                                    onManualPortChange = { p ->
                                        BridgeTrafficRegistry.updateFriendState {
                                            it.copy(manualProxyPort = p.toIntOrNull() ?: DEFAULT_PROXY_PORT)
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class BridgeConnectParams(
    val hostIp: String,
    val proxyPort: Int,
    val socksPort: Int,
    val dnsPort: Int,
    val portalPort: Int,
    val password: String
)

@Composable
private fun OwnerBridgeContent(
    ownerState: BridgeOwnerUiState,
    showHotspotPrompt: Boolean,
    onStartClick: () -> Unit,
    onForceStartAnyway: () -> Unit,
    onOpenHotspotSettings: () -> Unit,
    onStopClick: () -> Unit,
    onCopyText: (String, String) -> Unit,
    onUpdatePassword: (Boolean, String) -> Unit,
    onSelectDefaultQuota: (Long) -> Unit,
    onSelectDefaultSpeed: (Long) -> Unit,
    onDisconnectPeer: (String) -> Unit,
    onAllowPeer: (String) -> Unit
) {
    var pwdInput by remember(ownerState.password) { mutableStateOf(ownerState.password) }
    var pwdToggle by remember(ownerState.passwordEnabled) { mutableStateOf(ownerState.passwordEnabled) }

    // Hotspot Status Pill
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = ElevatedNavyCard,
        modifier = Modifier
            .fillMaxWidth()
            .border(
                1.dp,
                (if (ownerState.isHotspotActive) EmeraldPrimary else AmberWarning).copy(alpha = 0.4f),
                RoundedCornerShape(16.dp)
            )
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (ownerState.isHotspotActive) "نقطة الاتصال (Hotspot) نشطة ✅" else "نقطة الاتصال غير مفعّلة",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (ownerState.isHotspotActive) EmeraldPrimary else AmberWarning
                )
                Text(
                    text = if (ownerState.isHotspotActive) {
                        "عنوان نقطة الاتصال: ${ownerState.hostIp}"
                    } else {
                        "فعّل نقطة الاتصال ليستقبل أصدقاؤك الإنترنت عبر الجسر"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(onClick = onOpenHotspotSettings) {
                Text("الإعدادات", color = CyanSecondary, fontWeight = FontWeight.Bold)
            }
        }
    }

    AnimatedVisibility(visible = showHotspotPrompt && !ownerState.isRunning) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = AmberWarning.copy(alpha = 0.14f),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, AmberWarning.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "يرجى تفعيل نقطة الاتصال (Hotspot) أولاً ثم بدء البث، أو تشغيل الخادم الآن وتفعيلها لاحقاً.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onOpenHotspotSettings,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AmberWarning,
                            contentColor = MidnightBg
                        )
                    ) {
                        Text("تفعيل نقطة الاتصال", fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(
                        onClick = onForceStartAnyway,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                    ) {
                        Text("تشغيل الخادم الآن")
                    }
                }
            }
        }
    }

    if (!ownerState.isRunning) {
        Button(
            onClick = onStartClick,
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
                .testTag("bridge_start_sharing_button"),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = EmeraldPrimary,
                contentColor = MidnightBg
            )
        ) {
            Icon(Icons.Default.Bolt, contentDescription = null, modifier = Modifier.size(22.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text("بث إنترنت للأصدقاء 🚀", fontWeight = FontWeight.Bold, fontSize = 16.sp)
        }
    } else {
        Button(
            onClick = onStopClick,
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .testTag("bridge_stop_sharing_button"),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = CoralError,
                contentColor = Color.White
            )
        ) {
            Icon(Icons.Default.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text("إيقاف المشاركة 🔴", fontWeight = FontWeight.Bold, fontSize = 15.sp)
        }

        // QR Code & Connection Card for Friends without the App
        val qrMatrix = remember(ownerState.magicPortalUrl) {
            QrBeamCodec.generateQrMatrix(ownerState.magicPortalUrl)
        }
        Card(
            colors = CardDefaults.cardColors(containerColor = ElevatedNavyCard),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, EmeraldPrimary.copy(alpha = 0.35f), RoundedCornerShape(18.dp))
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "امسح الباركود لفتح صفحة التوصيل السحرية",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = EmeraldPrimary
                )
                if (qrMatrix != null) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = Color.White,
                        modifier = Modifier.size(164.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            BridgeQrMatrixCanvas(
                                matrix = qrMatrix,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .aspectRatio(1f)
                            )
                        }
                    }
                }

                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MidnightBg,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "Portal: ${ownerState.magicPortalUrl}",
                                fontFamily = JetBrainsMonoFontFamily,
                                style = MaterialTheme.typography.labelMedium,
                                color = EmeraldPrimary
                            )
                            Text(
                                text = "HTTP/HTTPS Proxy: ${ownerState.proxyAddressText}",
                                fontFamily = JetBrainsMonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White
                            )
                            Text(
                                text = "SOCKS5: ${ownerState.socksAddressText}  •  DNS UDP: ${ownerState.dnsPort}",
                                fontFamily = JetBrainsMonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                color = CyanSecondary
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = { onCopyText(ownerState.magicPortalUrl, "تم نسخ رابط صفحة التوصيل") },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("نسخ الرابط", maxLines = 1)
                    }
                    FilledTonalButton(
                        onClick = { onCopyText(ownerState.proxyAddressText, "تم نسخ عنوان البروكسي") },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                    ) {
                        Icon(Icons.Default.Router, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("نسخ البروكسي", maxLines = 1)
                    }
                }
            }
        }
    }

    // Smart Control Dashboard (always configurable before & during sharing)
    Card(
        colors = CardDefaults.cardColors(containerColor = ElevatedNavyCard),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, CyanSecondary.copy(alpha = 0.35f), RoundedCornerShape(18.dp))
            .testTag("smart_control_dashboard")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "لوحة التحكم الذكية",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = CyanSecondary
                )
                Surface(
                    shape = RoundedCornerShape(50),
                    color = EmeraldPrimary.copy(alpha = 0.16f)
                ) {
                    Text(
                        text = "${ownerState.activePeerCount} متصل • ${BridgeFormatters.formatBytes(ownerState.totalBytesShared)}",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = EmeraldPrimary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            // Password Protection
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Default.Lock, contentDescription = null, tint = AmberWarning, modifier = Modifier.size(18.dp))
                    Text("حماية بكلمة مرور اختيارية", style = MaterialTheme.typography.bodyMedium, color = Color.White)
                }
                Switch(
                    checked = pwdToggle,
                    onCheckedChange = { checked ->
                        pwdToggle = checked
                        onUpdatePassword(checked, pwdInput)
                    }
                )
            }

            AnimatedVisibility(visible = pwdToggle) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = pwdInput,
                        onValueChange = { pwdInput = it },
                        label = { Text("كلمة مرور المشاركة") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = { onUpdatePassword(true, pwdInput) },
                        modifier = Modifier.height(52.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary, contentColor = MidnightBg)
                    ) {
                        Text("حفظ", fontWeight = FontWeight.Bold)
                    }
                }
            }

            // Default Quota Selector
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "حصة البيانات لكل صديق:",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val quotaOptions = listOf(
                    0L,
                    200L * 1024L * 1024L,
                    500L * 1024L * 1024L,
                    1024L * 1024L * 1024L,
                    2L * 1024L * 1024L * 1024L
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    quotaOptions.forEach { q ->
                        FilterChip(
                            selected = ownerState.defaultQuotaBytes == q,
                            onClick = { onSelectDefaultQuota(q) },
                            label = { Text(BridgeFormatters.quotaLabel(q)) }
                        )
                    }
                }
            }

            // Default Speed Limit Selector
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(Icons.Default.Speed, contentDescription = null, tint = CyanSecondary, modifier = Modifier.size(16.dp))
                    Text(
                        text = "وضع السرعة القصوى لكل صديق:",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                val speedOptions = listOf(
                    0L,
                    512L * 1024L,
                    1024L * 1024L,
                    2L * 1024L * 1024L,
                    5L * 1024L * 1024L
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    speedOptions.forEach { s ->
                        FilterChip(
                            selected = ownerState.defaultSpeedLimitBps == s,
                            onClick = { onSelectDefaultSpeed(s) },
                            label = { Text(BridgeFormatters.speedLimitLabel(s)) }
                        )
                    }
                }
            }

            // Connected Devices List
            if (ownerState.peers.isEmpty()) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MidnightBg.copy(alpha = 0.7f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Devices,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = if (ownerState.isRunning) {
                                "في انتظار اتصال الأجهزة القريبة..."
                            } else {
                                "ستظهر هنا الأجهزة المتصلة، سرعة كل جهاز، وحجم استهلاكه فور بدء المشاركة."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ownerState.peers.forEach { peer ->
                        PeerDeviceCard(
                            peer = peer,
                            onDisconnect = { onDisconnectPeer(peer.ipAddress) },
                            onAllow = { onAllowPeer(peer.ipAddress) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PeerDeviceCard(
    peer: ConnectedPeerStats,
    onDisconnect: () -> Unit,
    onAllow: () -> Unit
) {
    val accent = when {
        peer.isBlocked || peer.isQuotaExceeded -> CoralError
        else -> EmeraldPrimary
    }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MidnightBg.copy(alpha = 0.85f),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = peer.deviceName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "IP: ${peer.ipAddress} • السرعة: ${BridgeFormatters.formatSpeed(peer.currentDownloadSpeedBps)} • المستهلك: ${BridgeFormatters.formatBytes(peer.totalConsumedBytes)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = CyanSecondary
                    )
                }

                if (peer.isBlocked) {
                    OutlinedButton(
                        onClick = onAllow,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(40.dp)
                    ) {
                        Text("إعادة السماح", color = EmeraldPrimary, style = MaterialTheme.typography.labelSmall)
                    }
                } else {
                    Button(
                        onClick = onDisconnect,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = CoralError.copy(alpha = 0.2f),
                            contentColor = CoralError
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(40.dp)
                    ) {
                        Text("فصل هذا الجهاز ✂️", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            if (peer.quotaLimitBytes > 0L) {
                LinearProgressIndicator(
                    progress = { peer.quotaProgress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(50)),
                    color = if (peer.isQuotaExceeded) CoralError else EmeraldPrimary,
                    trackColor = Color.White.copy(alpha = 0.12f)
                )
                Text(
                    text = if (peer.isQuotaExceeded) {
                        "انتهت الحصة (${BridgeFormatters.quotaLabel(peer.quotaLimitBytes)}) — تم القطع تلقائياً"
                    } else {
                        "الحصة: ${BridgeFormatters.formatBytes(peer.totalConsumedBytes)} / ${BridgeFormatters.quotaLabel(peer.quotaLimitBytes)}"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (peer.isQuotaExceeded) CoralError else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun FriendBridgeContent(
    friendState: com.example.bridge.BridgeFriendUiState,
    onRescan: () -> Unit,
    onConnectVpn: (host: String, httpPort: Int, socksPort: Int, dnsPort: Int, portalPort: Int, password: String) -> Unit,
    onStopVpn: () -> Unit,
    onPasswordChange: (String) -> Unit,
    onManualHostChange: (String) -> Unit,
    onManualPortChange: (String) -> Unit
) {
    val discovered = friendState.discoveredBridge

    Card(
        colors = CardDefaults.cardColors(containerColor = ElevatedNavyCard),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(
                1.dp,
                (if (friendState.isVpnConnected) EmeraldPrimary else CyanSecondary).copy(alpha = 0.42f),
                RoundedCornerShape(18.dp)
            )
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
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
                        imageVector = Icons.Default.VpnLock,
                        contentDescription = null,
                        tint = if (friendState.isVpnConnected) EmeraldPrimary else CyanSecondary
                    )
                    Text(
                        text = "جسر التطبيقات بدون روت (VPN)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }

                if (friendState.isScanning) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp, color = CyanSecondary)
                } else {
                    IconButton(onClick = onRescan, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Default.Refresh, contentDescription = "إعادة البحث", tint = CyanSecondary)
                    }
                }
            }

            if (discovered != null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = EmeraldPrimary.copy(alpha = 0.14f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "📡 تم اكتشاف جسر مشاركة من: ${discovered.ownerName}",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = EmeraldPrimary
                        )
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Text(
                                text = "Host: ${discovered.hostIp} • Proxy: ${discovered.proxyPort} • SOCKS5: ${discovered.socksPort}",
                                fontFamily = JetBrainsMonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White.copy(alpha = 0.85f)
                            )
                        }
                    }
                }
            } else if (friendState.statusMessage.isNotBlank()) {
                Text(
                    text = friendState.statusMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (discovered == null || discovered.passwordRequired) {
                if (discovered == null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = friendState.manualHost,
                            onValueChange = onManualHostChange,
                            label = { Text("عنوان المُشارك (IP)") },
                            singleLine = true,
                            modifier = Modifier.weight(1.4f)
                        )
                        OutlinedTextField(
                            value = friendState.manualProxyPort.toString(),
                            onValueChange = onManualPortChange,
                            label = { Text("البورت") },
                            singleLine = true,
                            modifier = Modifier.weight(0.8f)
                        )
                    }
                }

                if (discovered?.passwordRequired == true || friendState.enteredPassword.isNotEmpty()) {
                    OutlinedTextField(
                        value = friendState.enteredPassword,
                        onValueChange = onPasswordChange,
                        label = { Text("كلمة مرور المشاركة (إن وجدت)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            if (friendState.errorMessage.isNotBlank()) {
                Text(
                    text = friendState.errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = CoralError,
                    fontWeight = FontWeight.SemiBold
                )
            }

            if (friendState.isVpnConnected) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = EmeraldPrimary.copy(alpha = 0.16f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = friendState.statusMessage.ifBlank { "✅ متصل بكل التطبيقات والألعاب" },
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold,
                            color = EmeraldPrimary
                        )
                        Text(
                            text = "البيانات الممررة عبر الجسر: ${BridgeFormatters.formatBytes(friendState.vpnBytesTransferred)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White
                        )
                    }
                }

                Button(
                    onClick = onStopVpn,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("bridge_friend_stop_vpn_button"),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = CoralError, contentColor = Color.White)
                ) {
                    Text("إيقاف جسر الـ VPN 🔴", fontWeight = FontWeight.Bold)
                }
            } else {
                Button(
                    onClick = {
                        val host = discovered?.hostIp ?: friendState.manualHost.trim()
                        val httpPort = discovered?.proxyPort ?: friendState.manualProxyPort
                        val socksPort = discovered?.socksPort ?: friendState.manualSocksPort
                        val dnsPort = discovered?.dnsPort ?: DEFAULT_DNS_PORT
                        val portalPort = discovered?.portalPort ?: DEFAULT_PORTAL_PORT
                        onConnectVpn(host, httpPort, socksPort, dnsPort, portalPort, friendState.enteredPassword)
                    },
                    enabled = !friendState.isVpnConnecting,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp)
                        .testTag("bridge_friend_connect_vpn_button"),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = EmeraldPrimary,
                        contentColor = MidnightBg
                    )
                ) {
                    if (friendState.isVpnConnecting) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), color = MidnightBg, strokeWidth = 2.5.dp)
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Text("اتصال سريع بكل التطبيقات 🚀", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }
            }

            Text(
                text = "يمرر الألعاب (ببجي، فري فاير)، واتساب، والمتصفحات بالكامل عبر بروكسي صديقك بدون روت.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun BridgeQrMatrixCanvas(
    matrix: QrMatrixData,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val count = matrix.size
        if (count <= 0) return@Canvas
        val cellW = size.width / count
        val cellH = size.height / count
        val drawW = ceil(cellW.toDouble()).toFloat()
        val drawH = ceil(cellH.toDouble()).toFloat()
        val moduleColor = Color(0xFF070B12)

        for (y in 0 until count) {
            for (x in 0 until count) {
                if (matrix[x, y]) {
                    drawRect(
                        color = moduleColor,
                        topLeft = Offset(x * cellW, y * cellH),
                        size = Size(drawW, drawH)
                    )
                }
            }
        }
    }
}

private fun copyBridgeText(context: Context, text: String, toastMessage: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    cm?.setPrimaryClip(ClipData.newPlainText("Karti Bridge", text))
    Toast.makeText(context, toastMessage, Toast.LENGTH_SHORT).show()
}
