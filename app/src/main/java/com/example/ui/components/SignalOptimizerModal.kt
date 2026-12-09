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
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.WarningAmber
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
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Settings
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.CoralError
import com.example.ui.theme.CyanSecondary
import com.example.ui.theme.DeepNavySurface
import com.example.ui.theme.ElevatedNavyCard
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.GlassBorder
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.MidnightBg
import com.example.utils.AccessPointCandidate
import com.example.utils.QrBeamCodec
import com.example.utils.SignalOptimizerUiState
import com.example.utils.SwitchDiagnosticReport
import com.example.utils.SwitchResult
import com.example.utils.WifiSignalOptimizer

/**
 * Smart Suggestion Modal for Wi-Fi BSSID Roaming & Signal Optimization:
 * Displays current AP + sorted list of all discovered same-provider APs (with band, RSSI dBm, %)
 * and highlights any AP that is significantly stronger (+10 dBm or more).
 */
@Composable
fun SignalOptimizerModal(
    state: SignalOptimizerUiState,
    onSwitchToBestAp: (currentAp: AccessPointCandidate, bestAp: AccessPointCandidate) -> Unit,
    onForceReconnectStrongest: () -> Unit = {},
    onRescan: () -> Unit,
    onRequestLocationPermission: () -> Unit,
    onOpenLocationSettings: () -> Unit,
    onOpenWifiSettings: () -> Unit = {},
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
                    .padding(horizontal = 18.dp, vertical = 16.dp),
                contentAlignment = Alignment.Center
            ) {
                SignalOptimizerCardContent(
                    state = state,
                    onSwitchToBestAp = onSwitchToBestAp,
                    onForceReconnectStrongest = onForceReconnectStrongest,
                    onRescan = onRescan,
                    onRequestLocationPermission = onRequestLocationPermission,
                    onOpenLocationSettings = onOpenLocationSettings,
                    onOpenWifiSettings = onOpenWifiSettings,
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
                .padding(horizontal = 18.dp, vertical = 24.dp),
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
                    onForceReconnectStrongest = onForceReconnectStrongest,
                    onRescan = onRescan,
                    onRequestLocationPermission = onRequestLocationPermission,
                    onOpenLocationSettings = onOpenLocationSettings,
                    onOpenWifiSettings = onOpenWifiSettings,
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
    onForceReconnectStrongest: () -> Unit,
    onRescan: () -> Unit,
    onRequestLocationPermission: () -> Unit,
    onOpenLocationSettings: () -> Unit,
    onOpenWifiSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val borderColor = when (state) {
        is SignalOptimizerUiState.FoundBetterAp -> EmeraldPrimary.copy(alpha = 0.65f)
        is SignalOptimizerUiState.SwitchedSuccess -> EmeraldPrimary.copy(alpha = 0.75f)
        is SignalOptimizerUiState.AlreadyOptimal -> EmeraldPrimary.copy(alpha = 0.50f)
        is SignalOptimizerUiState.Error -> CoralError.copy(alpha = 0.55f)
        is SignalOptimizerUiState.SwitchOutcomeState -> {
            if (state.result == SwitchResult.FAILED || state.result == SwitchResult.UNSUPPORTED_ON_THIS_ANDROID_VERSION) {
                CoralError.copy(alpha = 0.55f)
            } else {
                AmberWarning.copy(alpha = 0.60f)
            }
        }
        is SignalOptimizerUiState.SystemApprovalRequired,
        is SignalOptimizerUiState.PermissionRequired,
        is SignalOptimizerUiState.LocationOff -> AmberWarning.copy(alpha = 0.55f)
        else -> CyanSecondary.copy(alpha = 0.55f)
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 460.dp)
            .heightIn(max = 660.dp)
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
            verticalArrangement = Arrangement.spacedBy(12.dp)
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
                            text = "فحص جميع أبراج نفس المزود بالمنطقة",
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
                            .padding(vertical = 22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(
                            color = EmeraldPrimary,
                            strokeWidth = 3.dp,
                            modifier = Modifier.size(44.dp)
                        )
                        Text(
                            text = "جاري مسح نقاط البث المحيطة لنفس المزود...",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            textAlign = TextAlign.Center
                        )
                        if (state.networkName.isNotBlank()) {
                            Text(
                                text = "الشبكة الحالية: ${state.networkName}",
                                style = MaterialTheme.typography.labelMedium,
                                color = CyanSecondary
                            )
                        }
                    }
                }

                is SignalOptimizerUiState.FoundBetterAp -> {
                    val gainDbm = (state.bestAp.rssiDbm - state.currentAp.rssiDbm).coerceAtLeast(1)
                    val gainPct = (state.bestAp.signalPercent - state.currentAp.signalPercent).coerceAtLeast(1)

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
                                text = "تم رصد ${state.sameProviderCount} نقاط بث لنفس المزود • الأفضل أقوى بـ +${gainDbm} dBm (+${gainPct}%)",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White.copy(alpha = 0.88f)
                            )
                            Text(
                                text = "قد يقرر نظام Android البقاء على النقطة الحالية، ولن يُؤكد التحويل إلا بعد تغيّر نقطة البث فعلياً.",
                                style = MaterialTheme.typography.labelSmall,
                                color = CyanSecondary.copy(alpha = 0.90f)
                            )
                        }
                    }

                    // Connected AP
                    ApSignalComparisonCard(
                        sectionLabel = "البرج الحالي المتصل",
                        ap = state.currentAp,
                        accentColor = if (state.currentAp.signalPercent < 40) CoralError else AmberWarning,
                        statusBadge = "متصل حالياً",
                        isStrongerRecommended = false,
                        modifier = Modifier.testTag("optimizer_current_ap_card")
                    )

                    // All discovered APs from the same provider sorted strongest -> weakest
                    Text(
                        text = "الأبراج الأخرى المكتشفة لنفس المزود (${state.otherAps.size}):",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = CyanSecondary
                    )

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        state.otherAps.forEachIndexed { index, ap ->
                            val deltaDbm = ap.rssiDbm - state.currentAp.rssiDbm
                            val isClearWinner = index == 0 || deltaDbm >= WifiSignalOptimizer.MIN_IMPROVEMENT_DBM
                            ApSignalComparisonCard(
                                sectionLabel = if (index == 0) "الأقوى المتاح" else "برج بديل #${index + 1}",
                                ap = ap,
                                accentColor = if (isClearWinner) EmeraldPrimary else CyanSecondary,
                                statusBadge = if (deltaDbm > 0) "+${deltaDbm} dBm" else "${deltaDbm} dBm",
                                isStrongerRecommended = deltaDbm >= WifiSignalOptimizer.MIN_IMPROVEMENT_DBM,
                                onClick = { onSwitchToBestAp(state.currentAp, ap) },
                                modifier = Modifier.testTag(
                                    if (index == 0) "optimizer_suggested_ap_card" else "optimizer_other_ap_$index"
                                )
                            )
                        }
                    }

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
                            text = "طلب الانتقال إلى أقوى نقطة ⚡",
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp
                        )
                    }

                    FilledTonalButton(
                        onClick = onForceReconnectStrongest,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("optimizer_force_reconnect_button"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text(
                            text = "محاولة الانتقال للأقوى ⚡",
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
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
                            Text("فحص جديد")
                        }
                        OutlinedButton(
                            onClick = {
                                if (!WifiSignalOptimizer.openSystemWifiChooser(context, state.currentAp, state.bestAp)) {
                                    onOpenWifiSettings()
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("optimizer_open_wifi_settings_button"),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Text("إعدادات Wi‑Fi", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }

                is SignalOptimizerUiState.Switching -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(
                            color = EmeraldPrimary,
                            strokeWidth = 3.dp,
                            modifier = Modifier.size(44.dp)
                        )
                        Text(
                            text = "جاري التحقق من الانتقال الفعلي...",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        Text(
                            text = state.statusNote,
                            style = MaterialTheme.typography.labelSmall,
                            color = CyanSecondary,
                            textAlign = TextAlign.Center
                        )
                        ApSignalComparisonCard(
                            sectionLabel = "البرج الحالي المتصل (قبل التحقق)",
                            ap = state.currentAp,
                            accentColor = AmberWarning,
                            statusBadge = "متصل حالياً",
                            isStrongerRecommended = false,
                            modifier = Modifier.testTag("optimizer_current_ap_card")
                        )
                        ApSignalComparisonCard(
                            sectionLabel = "النقطة المستهدفة للطلب",
                            ap = state.targetAp,
                            accentColor = CyanSecondary,
                            statusBadge = "قيد الطلب",
                            isStrongerRecommended = true,
                            modifier = Modifier.testTag("optimizer_target_ap_card")
                        )
                    }
                }

                is SignalOptimizerUiState.SwitchOutcomeState -> {
                    val accent = if (
                        state.result == SwitchResult.FAILED ||
                        state.result == SwitchResult.UNSUPPORTED_ON_THIS_ANDROID_VERSION
                    ) {
                        CoralError
                    } else {
                        AmberWarning
                    }
                    NoticePanel(
                        icon = Icons.Default.WarningAmber,
                        accentColor = accent,
                        message = state.message
                    )

                    ApSignalComparisonCard(
                        sectionLabel = "البرج الحالي المتصل فعلياً",
                        ap = state.currentAp,
                        accentColor = AmberWarning,
                        statusBadge = "لا يزال متصلاً",
                        isStrongerRecommended = false,
                        modifier = Modifier.testTag("optimizer_current_ap_card")
                    )

                    ApSignalComparisonCard(
                        sectionLabel = "النقطة المستهدفة (لم يُؤكد الانتقال)",
                        ap = state.targetAp,
                        accentColor = CyanSecondary,
                        statusBadge = state.result.name,
                        isStrongerRecommended = false,
                        modifier = Modifier.testTag("optimizer_target_ap_card")
                    )

                    Button(
                        onClick = {
                            if (!WifiSignalOptimizer.openSystemWifiChooser(context, state.currentAp, state.targetAp)) {
                                onOpenWifiSettings()
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("optimizer_open_wifi_settings_button"),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = CyanSecondary,
                            contentColor = MidnightBg
                        )
                    ) {
                        Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("اختيار الشبكة من النظام (إعدادات Wi‑Fi)", fontWeight = FontWeight.Bold)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        FilledTonalButton(
                            onClick = onRescan,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("optimizer_rescan_button"),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("فحص النتيجة")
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

                    SwitchDiagnosticCard(
                        diagnostic = state.diagnostic,
                        context = context
                    )
                }

                is SignalOptimizerUiState.SystemApprovalRequired -> {
                    NoticePanel(
                        icon = Icons.Default.WarningAmber,
                        accentColor = AmberWarning,
                        message = state.message
                    )

                    ApSignalComparisonCard(
                        sectionLabel = "نقطة البث المقترحة",
                        ap = state.targetAp,
                        accentColor = CyanSecondary,
                        statusBadge = "بانتظار الموافقة",
                        isStrongerRecommended = true
                    )

                    FilledTonalButton(
                        onClick = onForceReconnectStrongest,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("optimizer_force_reconnect_button"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text(
                            text = "محاولة الانتقال للأقوى ⚡",
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = onRescan,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("optimizer_rescan_button"),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = EmeraldPrimary,
                                contentColor = MidnightBg
                            )
                        ) {
                            Text("فحص النتيجة", fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = {
                                if (!WifiSignalOptimizer.openSystemWifiChooser(context, null, state.targetAp)) {
                                    onOpenWifiSettings()
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("optimizer_open_wifi_settings_button"),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Text("فتح إعدادات Wi‑Fi", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }

                    state.diagnostic?.let { diag ->
                        SwitchDiagnosticCard(diagnostic = diag, context = context)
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
                        sectionLabel = "نقطة البث المتصلة الآن (مؤكدة)",
                        ap = state.targetAp,
                        accentColor = EmeraldPrimary,
                        statusBadge = "متصل الآن",
                        isStrongerRecommended = true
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
                            Text("تم", fontWeight = FontWeight.Bold)
                        }
                    }

                    state.diagnostic?.let { diag ->
                        SwitchDiagnosticCard(diagnostic = diag, context = context)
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
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "أنت متصل حالياً بأفضل إشارة متاحة (${state.currentAp.signalPercent}%)",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )
                                Text(
                                    text = "لا يوجد برج أقوى متاح حالياً",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = CyanSecondary
                                )
                            }
                        }
                    }

                    ApSignalComparisonCard(
                        sectionLabel = "البرج الحالي المتصل",
                        ap = state.currentAp,
                        accentColor = EmeraldPrimary,
                        statusBadge = "${state.sameProviderCount} نقاط",
                        isStrongerRecommended = false,
                        modifier = Modifier.testTag("optimizer_current_ap_card")
                    )

                    if (state.otherAps.isNotEmpty()) {
                        Text(
                            text = "الأبراج الأخرى المكتشفة لنفس المزود (${state.otherAps.size}):",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = CyanSecondary
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            state.otherAps.forEachIndexed { index, ap ->
                                val deltaDbm = ap.rssiDbm - state.currentAp.rssiDbm
                                val canTapStronger = deltaDbm > 0
                                ApSignalComparisonCard(
                                    sectionLabel = "برج بديل #${index + 1}",
                                    ap = ap,
                                    accentColor = if (canTapStronger) EmeraldPrimary else CyanSecondary,
                                    statusBadge = if (deltaDbm > 0) "+${deltaDbm} dBm" else "${deltaDbm} dBm",
                                    isStrongerRecommended = false,
                                    onClick = if (canTapStronger) {
                                        { onSwitchToBestAp(state.currentAp, ap) }
                                    } else {
                                        null
                                    },
                                    modifier = Modifier.testTag("optimizer_other_ap_$index")
                                )
                            }
                        }
                    }

                    Button(
                        onClick = {},
                        enabled = false,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("optimizer_no_stronger_disabled_button"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text(
                            text = "لا يوجد برج أقوى متاح حالياً",
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    FilledTonalButton(
                        onClick = onForceReconnectStrongest,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("optimizer_force_reconnect_button"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text(
                            text = "محاولة الانتقال للأقوى ⚡",
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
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
                    state.diagnostic?.let { diag ->
                        SwitchDiagnosticCard(diagnostic = diag, context = context)
                    }
                }

                SignalOptimizerUiState.Hidden -> Unit
            }
        }
    }
}

@Composable
private fun ApSignalComparisonCard(
    sectionLabel: String,
    ap: AccessPointCandidate,
    accentColor: Color,
    statusBadge: String,
    isStrongerRecommended: Boolean,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null
) {
    val cardModifier = modifier
        .fillMaxWidth()
        .border(1.dp, accentColor.copy(alpha = 0.42f), RoundedCornerShape(16.dp))
        .let { base ->
            if (onClick != null) {
                base.clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick)
            } else {
                base
            }
        }

    Surface(
        modifier = cardModifier,
        shape = RoundedCornerShape(16.dp),
        color = ElevatedNavyCard
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Top label + band pill + stronger indicator + status badge
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    if (isStrongerRecommended) {
                        Icon(
                            imageVector = Icons.Default.ArrowUpward,
                            contentDescription = "إشارة أقوى",
                            tint = EmeraldPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                        Icon(
                            imageVector = Icons.Default.Star,
                            contentDescription = "توصية الأقوى",
                            tint = AmberWarning,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                    Text(
                        text = sectionLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = accentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (ap.bandLabel.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = CyanSecondary.copy(alpha = 0.16f)
                        ) {
                            Text(
                                text = ap.bandLabel,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = CyanSecondary,
                                softWrap = false,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                Surface(
                    shape = RoundedCornerShape(50),
                    color = accentColor.copy(alpha = 0.16f)
                ) {
                    Text(
                        text = statusBadge,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = accentColor,
                        softWrap = false,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            // Main row: Signal bars + Full SSID + BSSID + RSSI dBm & %
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SignalBarsIndicator(
                    activeBars = ap.bars,
                    activeColor = accentColor
                )

                Column(modifier = Modifier.weight(1f)) {
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            text = ap.ssid,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${ap.maskedBssid.ifBlank { ap.shortBssidSuffix }} • ${ap.rssiDbm} dBm",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = "${ap.signalPercent}%",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = accentColor,
                        softWrap = false
                    )
                    Text(
                        text = ap.qualityLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        softWrap = false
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

@Composable
private fun SwitchDiagnosticCard(
    diagnostic: SwitchDiagnosticReport,
    context: Context
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = ElevatedNavyCard,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, GlassBorder, RoundedCornerShape(16.dp))
            .testTag("optimizer_switch_diagnostic_card")
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "تشخيص محاولة التبديل (منقّح)",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = CyanSecondary
                )
                OutlinedButton(
                    onClick = {
                        runCatching {
                            val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cb?.setPrimaryClip(ClipData.newPlainText("Signal Optimizer Diag", diagnostic.toSafeSummary()))
                            Toast.makeText(context, "تم نسخ تشخيص التبديل", Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.height(36.dp),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = "نسخ تشخيص التبديل", modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("نسخ", style = MaterialTheme.typography.labelSmall)
                }
            }
            DiagnosticKeyValueRow("Before SSID", diagnostic.beforeSsid.ifBlank { "-" })
            DiagnosticKeyValueRow("Before BSSID", diagnostic.beforeBssidMasked.ifBlank { "-" })
            DiagnosticKeyValueRow("Before RSSI", if (diagnostic.beforeRssiDbm != 0) "${diagnostic.beforeRssiDbm} dBm" else "-")
            DiagnosticKeyValueRow("Target SSID", diagnostic.targetSsid.ifBlank { "-" })
            DiagnosticKeyValueRow("Target BSSID", diagnostic.targetBssidMasked.ifBlank { "-" })
            DiagnosticKeyValueRow("Target RSSI", if (diagnostic.targetRssiDbm != 0) "${diagnostic.targetRssiDbm} dBm" else "-")
            DiagnosticKeyValueRow("After SSID", diagnostic.afterSsid.ifBlank { "-" })
            DiagnosticKeyValueRow("After BSSID", diagnostic.afterBssidMasked.ifBlank { "-" })
            DiagnosticKeyValueRow("After RSSI", if (diagnostic.afterRssiDbm != 0) "${diagnostic.afterRssiDbm} dBm" else "-")
            DiagnosticKeyValueRow("Method used", diagnostic.methodUsed.ifBlank { "-" })
            DiagnosticKeyValueRow("SwitchResult", diagnostic.switchResult.name)
            DiagnosticKeyValueRow("Reason", WifiSignalOptimizer.redactMacsInText(diagnostic.reason).ifBlank { "-" })
            DiagnosticKeyValueRow("Verified", if (diagnostic.verified) "نعم" else "لا")
        }
    }
}

@Composable
private fun DiagnosticKeyValueRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            fontFamily = JetBrainsMonoFontFamily,
            fontSize = 11.sp,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
