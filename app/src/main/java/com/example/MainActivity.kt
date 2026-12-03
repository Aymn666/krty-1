package com.example

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import com.example.service.CardDispatchCoordinator
import com.example.service.ScannerLaunchMode
import com.example.service.SilentLoginState
import com.example.ui.components.KartiGradientBackground
import com.example.ui.components.SilentLoginStatusPill
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.ui.MainViewModel
import com.example.ui.components.SignalOptimizerModal
import com.example.ui.screens.HistoryScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.InAppScannerScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.DeepNavySurface
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.GlassBorder
import com.example.ui.theme.KartiTheme
import com.example.ui.theme.MidnightBg
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.utils.PermissionHelper
import com.example.utils.SignalOptimizerUiState

const val ROUTE_HOME = "home"
const val ROUTE_HISTORY = "history"
const val ROUTE_SETTINGS = "settings"
const val ROUTE_SCANNER = "scanner"

private data class NavTabItem(
    val route: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()
    private var openScannerTrigger by mutableIntStateOf(0)
    private var openSignalOptimizerTrigger by mutableIntStateOf(0)
    private var launchScannerMode by mutableStateOf(ScannerLaunchMode.REVIEW)
    private var launchedFromWidget by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(MidnightBg.toArgb()),
            navigationBarStyle = SystemBarStyle.dark(DeepNavySurface.toArgb())
        )
        consumeScannerExtras(intent)

        setContent {
            KartiTheme {
                KartiAppRoot(
                    viewModel = viewModel,
                    openScannerTrigger = openScannerTrigger,
                    openSignalOptimizerTrigger = openSignalOptimizerTrigger,
                    launchScannerMode = launchScannerMode,
                    launchedFromWidget = launchedFromWidget,
                    onResetScannerLaunchMode = {
                        launchScannerMode = ScannerLaunchMode.REVIEW
                        launchedFromWidget = false
                    },
                    onMoveToBackgroundIfWidget = {
                        if (launchedFromWidget && PermissionHelper.isOverlayGranted(this)) {
                            moveTaskToBack(true)
                        }
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeScannerExtras(intent)
    }

    private fun consumeScannerExtras(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_OPEN_IN_APP_SCANNER, false) == true) {
            val modeName = intent.getStringExtra(EXTRA_SCANNER_MODE)
            launchScannerMode = runCatching {
                if (modeName.isNullOrBlank()) ScannerLaunchMode.REVIEW else ScannerLaunchMode.valueOf(modeName)
            }.getOrDefault(ScannerLaunchMode.REVIEW)
            launchedFromWidget = intent.getBooleanExtra(EXTRA_FROM_WIDGET, false)
            openScannerTrigger++
            intent.removeExtra(EXTRA_OPEN_IN_APP_SCANNER)
            intent.removeExtra(EXTRA_SCANNER_MODE)
            intent.removeExtra(EXTRA_FROM_WIDGET)
        }
        if (intent?.getBooleanExtra(EXTRA_RUN_SIGNAL_OPTIMIZER, false) == true) {
            openSignalOptimizerTrigger++
            intent.removeExtra(EXTRA_RUN_SIGNAL_OPTIMIZER)
        }
    }

    companion object {
        const val EXTRA_OPEN_IN_APP_SCANNER = "extra_open_in_app_scanner"
        const val EXTRA_SCANNER_MODE = "extra_scanner_mode"
        const val EXTRA_FROM_WIDGET = "extra_from_widget"
        const val EXTRA_RUN_SIGNAL_OPTIMIZER = "extra_run_signal_optimizer"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KartiAppRoot(
    viewModel: MainViewModel,
    openScannerTrigger: Int,
    openSignalOptimizerTrigger: Int = 0,
    launchScannerMode: ScannerLaunchMode = ScannerLaunchMode.REVIEW,
    launchedFromWidget: Boolean = false,
    onResetScannerLaunchMode: () -> Unit = {},
    onMoveToBackgroundIfWidget: () -> Unit = {}
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val silentLoginState by CardDispatchCoordinator.silentLoginState.collectAsStateWithLifecycle()
    val signalOptimizerState by viewModel.signalOptimizerState.collectAsStateWithLifecycle()
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: ROUTE_HOME
    var pendingScannerAfterCameraGrant by remember { mutableStateOf(false) }
    var pendingSignalOptimizerAfterLocationGrant by remember { mutableStateOf(false) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.refreshPermissions()
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.refreshPermissions()
        if (granted && pendingScannerAfterCameraGrant) {
            pendingScannerAfterCameraGrant = false
            navController.navigate(ROUTE_SCANNER) {
                launchSingleTop = true
            }
        } else if (!granted) {
            pendingScannerAfterCameraGrant = false
            Toast.makeText(context, "صلاحية الكاميرا مطلوبة لمسح الكروت", Toast.LENGTH_SHORT).show()
            PermissionHelper.openAppDetailsSettings(context)
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.refreshPermissions()
        if (!granted) {
            PermissionHelper.openAppDetailsSettings(context)
        }
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshPermissions()
        val granted = PermissionHelper.isLocationGranted(context)
        if (granted && pendingSignalOptimizerAfterLocationGrant) {
            pendingSignalOptimizerAfterLocationGrant = false
            viewModel.startSignalOptimization()
        } else if (!granted) {
            pendingSignalOptimizerAfterLocationGrant = false
            Toast.makeText(
                context,
                "صلاحية الموقع مطلوبة لفحص نقاط البث المحيطة للواي فاي",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    val promptNextSpecialPermission: () -> Unit = {
        val perms = PermissionHelper.checkAllPermissions(context)
        when {
            perms.overlaySupported && !perms.overlayGranted -> {
                viewModel.markOverlaySettingsAttempted()
                Toast.makeText(context, "فعّل خيار الظهور فوق التطبيقات", Toast.LENGTH_SHORT).show()
                PermissionHelper.openOverlaySettings(context)
            }
            !perms.accessibilityGranted -> {
                Toast.makeText(context, "فعّل خدمة كرتي في إمكانية الوصول", Toast.LENGTH_SHORT).show()
                PermissionHelper.openAccessibilitySettings(context)
            }
            !perms.notificationListenerGranted -> {
                Toast.makeText(context, "فعّل راصد إشعارات الشبكة لكرتي", Toast.LENGTH_SHORT).show()
                PermissionHelper.openNotificationListenerSettings(context)
            }
            else -> {
                Toast.makeText(context, "جميع الصلاحيات مفعلة بالفعل ✅", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val batchPermissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshPermissions()
        promptNextSpecialPermission()
    }

    val triggerGrantAllPermissions: () -> Unit = {
        val missingRuntime = buildList {
            if (!PermissionHelper.isCameraGranted(context)) {
                add(Manifest.permission.CAMERA)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !PermissionHelper.isNotificationGranted(context)
            ) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (missingRuntime.isNotEmpty()) {
            batchPermissionsLauncher.launch(missingRuntime.toTypedArray())
        } else {
            promptNextSpecialPermission()
        }
    }

    val triggerSignalOptimizer: () -> Unit = {
        if (PermissionHelper.isLocationGranted(context)) {
            viewModel.startSignalOptimization()
        } else {
            pendingSignalOptimizerAfterLocationGrant = true
            locationPermissionLauncher.launch(PermissionHelper.requiredWifiScanPermissions())
        }
    }

    LaunchedEffect(openScannerTrigger) {
        if (openScannerTrigger > 0) {
            if (PermissionHelper.isCameraGranted(context)) {
                navController.navigate(ROUTE_SCANNER) {
                    launchSingleTop = true
                }
            } else {
                pendingScannerAfterCameraGrant = true
                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            }
        }
    }

    LaunchedEffect(openSignalOptimizerTrigger) {
        if (openSignalOptimizerTrigger > 0) {
            triggerSignalOptimizer()
        }
    }

    val tabs = listOf(
        NavTabItem(ROUTE_HOME, "الرئيسية", Icons.Filled.Home, Icons.Outlined.Home, "nav_home"),
        NavTabItem(ROUTE_HISTORY, "السجل", Icons.Filled.History, Icons.Outlined.History, "nav_history"),
        NavTabItem(ROUTE_SETTINGS, "الإعدادات", Icons.Filled.Settings, Icons.Outlined.Settings, "nav_settings")
    )

    val showChrome = currentRoute != ROUTE_SCANNER
    val showTopAppBar = showChrome && currentRoute != ROUTE_HOME

    val navigateToTab: (String) -> Unit = { route ->
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    KartiGradientBackground {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val useRail = maxWidth >= 600.dp

            Scaffold(
                modifier = Modifier.fillMaxSize(),
                containerColor = Color.Transparent,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                topBar = {
                    if (showTopAppBar) {
                        CenterAlignedTopAppBar(
                            title = {
                                Text(
                                    text = when (currentRoute) {
                                        ROUTE_HISTORY -> "سجل الكروت الممسوحة"
                                        ROUTE_SETTINGS -> "الإعدادات"
                                        else -> "كرتي"
                                    },
                                    style = MaterialTheme.typography.titleLarge,
                                    color = TextPrimary
                                )
                            },
                            colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                                containerColor = MidnightBg.copy(alpha = 0.85f),
                                titleContentColor = TextPrimary
                            ),
                            modifier = Modifier.windowInsetsPadding(WindowInsets.statusBars)
                        )
                    }
                },
                bottomBar = {
                    if (showChrome && !useRail) {
                        NavigationBar(
                            containerColor = DeepNavySurface.copy(alpha = 0.94f),
                            windowInsets = WindowInsets.navigationBars,
                            modifier = Modifier.border(0.5.dp, GlassBorder)
                        ) {
                            tabs.forEach { tab ->
                                val selected = currentRoute == tab.route
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { navigateToTab(tab.route) },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                            contentDescription = tab.label
                                        )
                                    },
                                    label = { Text(tab.label) },
                                    modifier = Modifier.testTag(tab.testTag),
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = MidnightBg,
                                        selectedTextColor = EmeraldPrimary,
                                        indicatorColor = EmeraldPrimary,
                                        unselectedIconColor = TextSecondary,
                                        unselectedTextColor = TextSecondary
                                    )
                                )
                            }
                        }
                    }
                }
            ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (showChrome && useRail) {
                    NavigationRail(
                        containerColor = DeepNavySurface,
                        modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBars)
                    ) {
                        tabs.forEach { tab ->
                            val selected = currentRoute == tab.route
                            NavigationRailItem(
                                selected = selected,
                                onClick = {
                                    navController.navigate(tab.route) {
                                        popUpTo(navController.graph.findStartDestination().id) {
                                            saveState = true
                                        }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = tab.label
                                    )
                                },
                                label = { Text(tab.label) },
                                modifier = Modifier.testTag(tab.testTag),
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = MidnightBg,
                                    selectedTextColor = EmeraldPrimary,
                                    indicatorColor = EmeraldPrimary,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            )
                        }
                    }
                }

                NavHost(
                    navController = navController,
                    startDestination = ROUTE_HOME,
                    enterTransition = { fadeIn(tween(300)) },
                    exitTransition = { fadeOut(tween(300)) },
                    modifier = Modifier.weight(1f)
                ) {
                    composable(ROUTE_HOME) {
                        HomeScreen(
                            uiState = uiState,
                            onRequestCameraPermission = {
                                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                            },
                            onRequestNotificationPermission = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            },
                            onRequestAllPermissions = triggerGrantAllPermissions,
                            onOpenOverlaySettings = {
                                viewModel.markOverlaySettingsAttempted()
                                PermissionHelper.openOverlaySettings(context)
                            },
                            onOpenAppDetailsSettings = {
                                PermissionHelper.openAppDetailsSettings(context)
                            },
                            onOpenNotificationListenerSettings = {
                                PermissionHelper.openNotificationListenerSettings(context)
                            },
                            onOpenAccessibilitySettings = {
                                PermissionHelper.openAccessibilitySettings(context)
                            },
                            onOpenInAppScanner = {
                                onResetScannerLaunchMode()
                                navController.navigate(ROUTE_SCANNER)
                            },
                            onOpenPortalWithScanner = {
                                viewModel.openCaptivePortalWithScanner()
                            },
                            onStartOverlayScanner = {
                                val launched = viewModel.launchScannerOverlay()
                                if (!launched) {
                                    onResetScannerLaunchMode()
                                    navController.navigate(ROUTE_SCANNER)
                                }
                            },
                            onToggleFloatingBubble = {
                                if (uiState.isBubbleRunning) {
                                    viewModel.stopFloatingBubble()
                                } else {
                                    viewModel.markOverlaySettingsAttempted()
                                    if (uiState.permissions.overlayGranted) {
                                        viewModel.startFloatingBubble()
                                    } else {
                                        PermissionHelper.openOverlaySettings(context)
                                    }
                                }
                            },
                            onCopyCode = { code -> viewModel.copyCardCode(code) },
                            onOpenCaptivePortal = { viewModel.openCaptivePortal() },
                            onOptimizeSignal = triggerSignalOptimizer,
                            onNavigateToHistory = { navigateToTab(ROUTE_HISTORY) },
                            onNavigateToSettings = { navigateToTab(ROUTE_SETTINGS) }
                        )
                    }

                    composable(ROUTE_HISTORY) {
                        HistoryScreen(
                            cards = uiState.cardHistory,
                            onCopyCode = { code -> viewModel.copyCardCode(code) },
                            onReDispatchCode = { code -> viewModel.reDispatchCardCode(code) },
                            onDeleteCard = { id -> viewModel.deleteCard(id) },
                            onClearAll = { viewModel.clearAllHistory() }
                        )
                    }

                    composable(ROUTE_SETTINGS) {
                        SettingsScreen(
                            settings = uiState.settings,
                            onAutoFlashChange = viewModel::setAutoFlash,
                            onVibrationChange = viewModel::setVibration,
                            onAutoFillChange = viewModel::setAutoFill,
                            onAutoClickChange = viewModel::setAutoClick,
                            onSaveHistoryChange = viewModel::setSaveHistory,
                            onFloatingBubbleChange = viewModel::setFloatingBubbleEnabled
                        )
                    }

                    composable(ROUTE_SCANNER) {
                        InAppScannerScreen(
                            initialFlashEnabled = uiState.settings.autoFlashEnabled,
                            vibrationEnabled = uiState.settings.vibrationEnabled,
                            scanMode = launchScannerMode,
                            onSilentSubmitted = {
                                val wasFromWidget = launchedFromWidget
                                navController.popBackStack()
                                onMoveToBackgroundIfWidget()
                                onResetScannerLaunchMode()
                                if (wasFromWidget && !PermissionHelper.isOverlayGranted(context)) {
                                    // Keep app visible so the in-app Status Pill shows progress
                                }
                            },
                            onClose = {
                                onResetScannerLaunchMode()
                                navController.popBackStack()
                            }
                        )
                    }
                }
            }
        }

        // In-app fallback Status Pill when system overlay permission is not granted
        AnimatedVisibility(
            visible = silentLoginState !is SilentLoginState.Idle && !uiState.permissions.overlayGranted,
            enter = slideInVertically { -it } + fadeIn(),
            exit = slideOutVertically { -it } + fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            SilentLoginStatusPill(
                state = silentLoginState,
                onOpenPortal = {
                    val code = when (val s = silentLoginState) {
                        is SilentLoginState.Error -> s.code
                        is SilentLoginState.Connecting -> s.code
                        is SilentLoginState.Success -> s.code
                        is SilentLoginState.Idle -> null
                    }
                    CardDispatchCoordinator.clearSilentLoginState()
                    CardDispatchCoordinator.openInAppPortal(
                        context = context,
                        autoStartScanner = false,
                        prefillCode = code,
                        forceAutoClick = true
                    )
                },
                onDismiss = {
                    CardDispatchCoordinator.clearSilentLoginState()
                }
            )
        }

        if (signalOptimizerState !is SignalOptimizerUiState.Hidden) {
            SignalOptimizerModal(
                state = signalOptimizerState,
                onSwitchToBestAp = { currentAp, bestAp ->
                    viewModel.switchToStrongerAp(currentAp, bestAp)
                },
                onForceReconnectStrongest = {
                    viewModel.forceReconnectStrongest()
                },
                onRescan = triggerSignalOptimizer,
                onRequestLocationPermission = {
                    pendingSignalOptimizerAfterLocationGrant = true
                    locationPermissionLauncher.launch(PermissionHelper.requiredWifiScanPermissions())
                },
                onOpenLocationSettings = {
                    PermissionHelper.openLocationSettings(context)
                },
                onOpenWifiSettings = {
                    CardDispatchCoordinator.openWifiSettings(context)
                },
                onDismiss = { viewModel.dismissSignalOptimizer() }
            )
        }
        }
    }
}
