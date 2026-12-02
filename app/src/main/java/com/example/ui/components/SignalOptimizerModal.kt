package com.example.ui.components

import androidx.compose.animation.animateContentSize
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Refresh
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.CoralError
import com.example.ui.theme.CyanSecondary
import com.example.ui.theme.DeepNavySurface
import com.example.ui.theme.ElevatedNavyCard
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.MidnightBg
import com.example.utils.AccessPointCandidate
import com.example.utils.QrBeamCodec
import com.example.utils.SignalOptimizerUiState

/**
 * Smart Suggestion Modal for Wi-Fi BSSID Roaming & Signal Optimization:
 * Works safely inside Activities (Dialog) and Service overlays (WindowManager full-screen Box).
 */
@Composable
fun SignalOptimizerModal(
    state: SignalOptimizerUiState,
    onSwitchToBestAp: (currentAp: AccessPointCandidate, bestAp: AccessPointCandidate) -> Unit,
    onRescan: () -> Unit,
    onRequestLocationPermission: () -> Unit,
    onOpenLocationSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    if (state is SignalOptimizerUiState.Hidden) return

    val context = LocalContext.current
    val hostActivity = remember(context) { QrBeamCodec.findHostActivity(context) }

    if (hostActivity != null) {
        Dialog(
            onDismissRequest = onDismiss,
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                contentAlignment = Alignment.Center
            ) {
                SignalOptimizerCardContent(
                    state = state,
                    onSwitchToBestAp = onSwitchToBestAp,
                    onRescan = onRescan,
                    onRequestLocationPermission = onRequestLocationPermission,
                    onOpenLocationSettings = onOpenLocationSettings,
                    onDismiss = onDismiss
                )
            }
        }
    } else {
        val interactionSource = remember { MutableInteractionSource() }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.78f))
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = onDismiss
                )
                .padding(horizontal = 20.dp, vertical = 24.dp),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                )
            ) {
                SignalOptimizerCardContent(
                    state = state,
                    onSwitchToBestAp = onSwitchToBestAp,
                    onRescan = onRescan,
                    onRequestLocationPermission = onRequestLocationPermission,
                    onOpenLocationSettings = onOpenLocationSettings,
                    onDismiss = onDismiss
                )
            }
        }
    }
}

@Composable
private fun SignalOptimizerCardContent(
    state: SignalOptimizerUiState,
    onSwitchToBestAp: (AccessPointCandidate, AccessPointCandidate) -> Unit,
    onRescan: () -> Unit,
    onRequestLocationPermission: () -> Unit,
    onOpenLocationSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val borderColor = when (state) {
        is SignalOptimizerUiState.FoundBetterAp -> EmeraldPrimary.copy(alpha = 0.65f)
        is SignalOptimizerUiState.SwitchedSuccess -> EmeraldPrimary.copy(alpha = 0.75f)
        is SignalOptimizerUiState.AlreadyOptimal -> EmeraldPrimary.copy(alpha = 0.50f)
        is SignalOptimizerUiState.Error -> CoralError.copy(alpha = 0.55f)
        is SignalOptimizerUiState.PermissionRequired,
        is SignalOptimizerUiState.LocationOff -> AmberWarning.copy(alpha = 0.55f)
        else -> CyanSecondary.copy(alpha = 0.55f)
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 440.dp)
            .border(1.5.dp, borderColor, RoundedCornerShape(26.dp))
            .animateContentSize()
            .testTag("signal_optimizer_modal"),
        shape = RoundedCornerShape(26.dp),
        color = DeepNavySurface,
        tonalElevation = 12.dp,
        shadowElevation = 16.dp
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Top Header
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
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(EmeraldPrimary.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.NetworkCheck,
                            contentDescription = null,
                            tint = EmeraldPrimary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Column {
                        Text(
                            text = "قناص الإشارة الأقوى",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "تحسين الاتصال بين أبراج نفس الشبكة",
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
                        .testTag("optimizer_close_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "إغلاق نافذة تحسين الاتصال",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            when (state) {
                is SignalOptimizerUiState.Scanning -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(
                            color = EmeraldPrimary,
                            strokeWidth = 3.dp,
                            modifier = Modifier.size(44.dp)
                        )
                        Text(
                            text = "جاري فحص نقاط البث المحيطة لنفس الشبكة...",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            textAlign = TextAlign.Center
                        )
                        if (state.networkName.isNotBlank()) {
                            Text(
                                text = "الشبكة: ${state.networkName}",
                                style = MaterialTheme.typography.labelMedium,
                                color = CyanSecondary
                            )
                        }
                    }
                }

                is SignalOptimizerUiState.FoundBetterAp -> {
                    val gainPercent = (state.bestAp.signalPercent - state.currentAp.signalPercent).coerceAtLeast(1)

                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = EmeraldPrimary.copy(alpha = 0.14f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, EmeraldPrimary.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "تم العثور على إشارة أقوى لنفس الشبكة! 🚀",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = EmeraldPrimary
                            )
                            Text(
                                text = "الشبكة: ${state.currentAp.ssid} • تم رصد ${state.sameSsidCount} نقاط بث (+$gainPercent% أقوى)",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White.copy(alpha = 0.88f)
                            )
                        }
                    }

                    // Visual Side-by-Side / Stacked Comparison
                    ApSignalComparisonCard(
                        title = "الإشارة الحالية",
                        ap = state.currentAp,
                        accentColor = if (state.currentAp.signalPercent < 40) CoralError else AmberWarning,
                        badgeText = "الحالية",
                        modifier = Modifier.testTag("optimizer_current_ap_card")
                    )

                    ApSignalComparisonCard(
                        title = "الإشارة المقترحة",
                        ap = state.bestAp,
                        accentColor = EmeraldPrimary,
                        badgeText = "+$gainPercent% أقوى",
                        modifier = Modifier.testTag("optimizer_suggested_ap_card")
                    )

                    Text(
                        text = "سيتم التحويل لنقطة البث الأقوى مع الحفاظ على جلسة الاتصال وبنفس الكرت دون إعادة إدخاله.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Button(
                        onClick = { onSwitchToBestAp(state.currentAp, state.bestAp) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .testTag("optimizer_switch_ap_button"),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = EmeraldPrimary,
                            contentColor = MidnightBg
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Default.Bolt,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "الانتقال للأقوى الآن ⚡",
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = onRescan,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("optimizer_rescan_button"),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("إعادة الفحص")
                        }
                        OutlinedButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Text("إبقاء الحالية")
                        }
                    }
                }

                is SignalOptimizerUiState.Switching -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(
                            color = EmeraldPrimary,
                            strokeWidth = 3.dp,
                            modifier = Modifier.size(44.dp)
                        )
                        Text(
                            text = "جاري التحويل لأقوى نقطة بث...",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        Text(
                            text = "${state.targetAp.ssid} (${state.targetAp.signalPercent}%)",
                            style = MaterialTheme.typography.labelMedium,
                            color = CyanSecondary
                        )
                    }
                }

                is SignalOptimizerUiState.SwitchedSuccess -> {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = EmeraldPrimary.copy(alpha = 0.16f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, EmeraldPrimary.copy(alpha = 0.55f), RoundedCornerShape(16.dp))
                            .testTag("optimizer_switched_success_box")
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = EmeraldPrimary,
                                modifier = Modifier.size(26.dp)
                            )
                            Text(
                                text = state.message,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                        }
                    }

                    ApSignalComparisonCard(
                        title = "الإشارة المتصلة الآن",
                        ap = state.targetAp,
                        accentColor = EmeraldPrimary,
                        badgeText = "الأقوى",
                        modifier = Modifier
                    )

                    Button(
                        onClick = onDismiss,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("optimizer_done_button"),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = EmeraldPrimary,
                            contentColor = MidnightBg
                        )
                    ) {
                        Text("تم", fontWeight = FontWeight.Bold)
                    }
                }

                is SignalOptimizerUiState.AlreadyOptimal -> {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = EmeraldPrimary.copy(alpha = 0.14f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, EmeraldPrimary.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                            .testTag("optimizer_already_optimal_box")
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = EmeraldPrimary,
                                modifier = Modifier.size(26.dp)
                            )
                            Text(
                                text = "✅ أنت متصل حالياً بأفضل وأقوى إشارة متاحة (الإشارة ${state.currentAp.signalPercent}%)",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                        }
                    }

                    ApSignalComparisonCard(
                        title = "نقطة البث الحالية",
                        ap = state.currentAp,
                        accentColor = EmeraldPrimary,
                        badgeText = "${state.sameSsidCount} نقاط مرصودة",
                        modifier = Modifier
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = onRescan,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("optimizer_rescan_button"),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("فحص مجدداً")
                        }
                        Button(
                            onClick = onDismiss,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("optimizer_done_button"),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = EmeraldPrimary,
                                contentColor = MidnightBg
                            )
                        ) {
                            Text("حسناً", fontWeight = FontWeight.Bold)
                        }
                    }
                }

                is SignalOptimizerUiState.PermissionRequired -> {
                    NoticePanel(
                        icon = Icons.Default.LocationOn,
                        accentColor = AmberWarning,
                        message = state.message
                    )
                    Button(
                        onClick = onRequestLocationPermission,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("optimizer_grant_location_button"),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = CyanSecondary,
                            contentColor = MidnightBg
                        )
                    ) {
                        Text("السماح بصلاحية الموقع", fontWeight = FontWeight.Bold)
                    }
                }

                is SignalOptimizerUiState.LocationOff -> {
                    NoticePanel(
                        icon = Icons.Default.LocationOn,
                        accentColor = AmberWarning,
                        message = state.message
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = onOpenLocationSettings,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("optimizer_open_location_settings_button"),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = AmberWarning,
                                contentColor = MidnightBg
                            )
                        ) {
                            Text("تفعيل الموقع", fontWeight = FontWeight.Bold)
                        }
                        FilledTonalButton(
                            onClick = onRescan,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Text("إعادة المحاولة")
                        }
                    }
                }

                is SignalOptimizerUiState.Error -> {
                    NoticePanel(
                        icon = Icons.Default.WarningAmber,
                        accentColor = CoralError,
                        message = state.message
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        FilledTonalButton(
                            onClick = onRescan,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("optimizer_retry_button"),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("إعادة المحاولة")
                        }
                        OutlinedButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Text("إغلاق")
                        }
                    }
                }

                SignalOptimizerUiState.Hidden -> Unit
            }
        }
    }
}

@Composable
private fun ApSignalComparisonCard(
    title: String,
    ap: AccessPointCandidate,
    accentColor: Color,
    badgeText: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, accentColor.copy(alpha = 0.40f), RoundedCornerShape(16.dp)),
        shape = RoundedCornerShape(16.dp),
        color = ElevatedNavyCard
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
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
                    SignalBarsIndicator(
                        activeBars = ap.bars,
                        activeColor = accentColor
                    )
                    Column {
                        Text(
                            text = "$title: ${ap.signalPercent}% — ${ap.qualityLabel}",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Text(
                                text = "AP ..${ap.shortBssidSuffix} • ${ap.rssiDbm} dBm",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Surface(
                    shape = RoundedCornerShape(50),
                    color = accentColor.copy(alpha = 0.16f)
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = accentColor,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            LinearProgressIndicator(
                progress = { (ap.signalPercent / 100f).coerceIn(0.05f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(50)),
                color = accentColor,
                trackColor = Color.White.copy(alpha = 0.10f)
            )
        }
    }
}

@Composable
private fun SignalBarsIndicator(
    activeBars: Int,
    activeColor: Color,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.height(22.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        for (bar in 1..4) {
            val barHeight = (6 + bar * 4).dp
            val isLit = bar <= activeBars
            Box(
                modifier = Modifier
                    .width(5.dp)
                    .height(barHeight)
                    .clip(RoundedCornerShape(2.dp))
                    .background(if (isLit) activeColor else Color.White.copy(alpha = 0.18f))
            )
        }
    }
}

@Composable
private fun NoticePanel(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    accentColor: Color,
    message: String
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = accentColor.copy(alpha = 0.14f),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, accentColor.copy(alpha = 0.42f), RoundedCornerShape(16.dp))
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(24.dp)
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White
            )
        }
    }
}
