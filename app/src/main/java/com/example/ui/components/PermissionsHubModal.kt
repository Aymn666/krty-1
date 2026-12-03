package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsNone
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.CoralError
import com.example.ui.theme.CyanSecondary
import com.example.ui.theme.EmeraldGradientEnd
import com.example.ui.theme.EmeraldGradientStart
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.GlassBorder
import com.example.ui.theme.GlassCardBg
import com.example.ui.theme.GlassModalBg
import com.example.ui.theme.MidnightBg
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.utils.PermissionStatus

@Composable
fun PermissionsHubModal(
    permissions: PermissionStatus,
    hasAttemptedOverlayGrant: Boolean,
    onGrantAllPermissions: () -> Unit,
    onRequestCameraPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenNotificationListenerSettings: () -> Unit,
    onOpenAppDetailsSettings: () -> Unit,
    onOpenPortalWithScanner: () -> Unit,
    onOpenCaptivePortal: () -> Unit,
    onShowOverlayBlockedDialog: () -> Unit,
    onDismiss: () -> Unit
) {
    var visible by remember { mutableStateOf(false) }
    var showOverlayGuide by remember { mutableStateOf(false) }
    var showAccessibilityGuide by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        visible = true
    }

    val core4GrantedCount = remember(permissions) {
        listOf(
            permissions.cameraGranted,
            permissions.overlayGranted || !permissions.overlaySupported,
            permissions.accessibilityGranted,
            permissions.notificationsGranted
        ).count { it }
    }
    val all4CoreGranted = core4GrantedCount == 4

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.62f))
                .padding(horizontal = 12.dp, vertical = 16.dp),
            contentAlignment = Alignment.BottomCenter
        ) {
            AnimatedVisibility(
                visible = visible,
                enter = fadeIn(tween(300, easing = FastOutSlowInEasing)) +
                    slideInVertically(
                        initialOffsetY = { it / 2 },
                        animationSpec = tween(300, easing = FastOutSlowInEasing)
                    )
            ) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 600.dp)
                        .heightIn(max = 680.dp)
                        .navigationBarsPadding()
                        .border(
                            width = 1.dp,
                            brush = Brush.linearGradient(
                                listOf(
                                    EmeraldPrimary.copy(alpha = 0.45f),
                                    GlassBorder,
                                    CyanSecondary.copy(alpha = 0.40f)
                                )
                            ),
                            shape = RoundedCornerShape(24.dp)
                        )
                        .testTag("permissions_hub_modal"),
                    shape = RoundedCornerShape(24.dp),
                    color = GlassModalBg,
                    tonalElevation = 12.dp
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        // Modal Header
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(42.dp)
                                        .clip(CircleShape)
                                        .background(
                                            Brush.linearGradient(
                                                listOf(
                                                    EmeraldPrimary.copy(alpha = 0.28f),
                                                    CyanSecondary.copy(alpha = 0.24f)
                                                )
                                            )
                                        )
                                        .border(1.dp, EmeraldPrimary.copy(alpha = 0.4f), CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Security,
                                        contentDescription = null,
                                        tint = EmeraldPrimary,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                                Column {
                                    Text(
                                        text = "مركز الصلاحيات والخدمات",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = TextPrimary
                                    )
                                    Text(
                                        text = if (all4CoreGranted) {
                                            "4/4 مفعلة ✅ — جاهز بالكامل"
                                        } else {
                                            "$core4GrantedCount/4 مفعلة ⚠️ — فعّل المتبقي للعمل السلس"
                                        },
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (all4CoreGranted) EmeraldPrimary else AmberWarning
                                    )
                                }
                            }

                            IconButton(
                                onClick = onDismiss,
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("permissions_hub_close")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "إغلاق",
                                    tint = TextSecondary
                                )
                            }
                        }

                        // Single Batch Grant All Button
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(54.dp)
                                .shadow(
                                    elevation = 10.dp,
                                    shape = RoundedCornerShape(14.dp),
                                    ambientColor = EmeraldPrimary.copy(alpha = 0.4f),
                                    spotColor = EmeraldPrimary.copy(alpha = 0.4f)
                                )
                                .clip(RoundedCornerShape(14.dp))
                                .background(
                                    Brush.horizontalGradient(
                                        listOf(EmeraldGradientStart, EmeraldGradientEnd)
                                    )
                                )
                        ) {
                            Button(
                                onClick = onGrantAllPermissions,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag("perm_grant_all_button"),
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color.Transparent,
                                    contentColor = MidnightBg
                                ),
                                contentPadding = PaddingValues(horizontal = 16.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.DoneAll,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = if (all4CoreGranted && permissions.notificationListenerGranted) {
                                        "جميع الصلاحيات مفعلة ✅"
                                    } else {
                                        "السماح بكل الصلاحيات ✅"
                                    },
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp
                                )
                            }
                        }

                        // 1. Camera Permission
                        GlassPermissionRow(
                            title = "الكاميرا (Camera)",
                            description = "لمسح أرقام كروت مايكروتك محلياً دون إنترنت",
                            icon = Icons.Default.CameraAlt,
                            isGranted = permissions.cameraGranted,
                            buttonTag = "perm_camera_button",
                            onActivate = onRequestCameraPermission
                        )

                        // 2. Overlay Permission
                        GlassPermissionRow(
                            title = "الظهور فوق التطبيقات (Overlay)",
                            description = if (!permissions.overlaySupported) {
                                "غير مدعوم على هذا النظام — استخدم البوابة والمسح المباشر"
                            } else {
                                "لعرض الأيقونة العائمة ونافذة المسح فوق صفحة البوابة"
                            },
                            icon = Icons.Default.Layers,
                            isGranted = permissions.overlayGranted,
                            buttonTag = "perm_overlay_button",
                            onActivate = {
                                if (!permissions.overlaySupported) {
                                    onShowOverlayBlockedDialog()
                                } else {
                                    onOpenOverlaySettings()
                                }
                            },
                            secondaryActionLabel = if (!permissions.overlayGranted) "حل مشكلة إطفاء الزر" else null,
                            onSecondaryAction = { showOverlayGuide = !showOverlayGuide }
                        )

                        AnimatedVisibility(
                            visible = !permissions.overlayGranted &&
                                (showOverlayGuide || hasAttemptedOverlayGrant || !permissions.overlaySupported)
                        ) {
                            HubOverlayGuideCard(
                                overlaySupported = permissions.overlaySupported,
                                onOpenAppDetails = onOpenAppDetailsSettings,
                                onOpenOverlaySettings = onOpenOverlaySettings,
                                onOpenPortalWithScanner = onOpenPortalWithScanner
                            )
                        }

                        // 3. Accessibility Service Permission
                        GlassPermissionRow(
                            title = "إمكانية الوصول (Accessibility)",
                            description = "لملء رقم الكرت والضغط على زر تسجيل الدخول تلقائياً",
                            icon = Icons.Default.AccessibilityNew,
                            isGranted = permissions.accessibilityGranted,
                            buttonTag = "perm_accessibility_button",
                            onActivate = onOpenAccessibilitySettings,
                            secondaryActionLabel = "خطوات التفعيل",
                            onSecondaryAction = { showAccessibilityGuide = !showAccessibilityGuide }
                        )

                        AnimatedVisibility(visible = showAccessibilityGuide) {
                            HubAccessibilityGuideCard(
                                onOpenSettings = onOpenAccessibilitySettings,
                                onOpenAppDetails = onOpenAppDetailsSettings,
                                onOpenPortalFallback = onOpenCaptivePortal
                            )
                        }

                        // 4. Notifications Permission
                        GlassPermissionRow(
                            title = "الإشعارات (Notifications)",
                            description = "لتشغيل خدمة الأيقونة العائمة وجسر الإنترنت بسلاسة",
                            icon = Icons.Default.NotificationsNone,
                            isGranted = permissions.notificationsGranted,
                            buttonTag = "perm_post_notif_button",
                            onActivate = onRequestNotificationPermission
                        )

                        // 5. Notification Listener (Preserved existing capability)
                        GlassPermissionRow(
                            title = "راصد إشعارات الشبكة",
                            description = "لاكتشاف إشعار «تسجيل الدخول إلى شبكة Wi-Fi» تلقائياً",
                            icon = Icons.Default.NotificationsActive,
                            isGranted = permissions.notificationListenerGranted,
                            buttonTag = "perm_notif_listener_button",
                            onActivate = onOpenNotificationListenerSettings
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GlassPermissionRow(
    title: String,
    description: String,
    icon: ImageVector,
    isGranted: Boolean,
    buttonTag: String,
    onActivate: () -> Unit,
    secondaryActionLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null
) {
    val accent = if (isGranted) EmeraldPrimary else AmberWarning
    GlassCard(
        cornerRadius = 16.dp,
        borderColor = if (isGranted) EmeraldPrimary.copy(alpha = 0.28f) else GlassBorder
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(
                            listOf(
                                accent.copy(alpha = 0.28f),
                                accent.copy(alpha = 0.08f)
                            )
                        )
                    )
                    .border(1.dp, accent.copy(alpha = 0.35f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = accent,
                    modifier = Modifier.size(21.dp)
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
                if (secondaryActionLabel != null && onSecondaryAction != null) {
                    TextButton(
                        onClick = onSecondaryAction,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Text(
                            text = secondaryActionLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = CyanSecondary
                        )
                    }
                }
            }

            if (isGranted) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = EmeraldPrimary.copy(alpha = 0.16f)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = "مفعل",
                            tint = EmeraldPrimary,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "مفعل",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = EmeraldPrimary
                        )
                    }
                }
            } else {
                Button(
                    onClick = onActivate,
                    modifier = Modifier
                        .height(44.dp)
                        .testTag(buttonTag),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CyanSecondary,
                        contentColor = TextPrimary
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp)
                ) {
                    Text("تفعيل", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun HubOverlayGuideCard(
    overlaySupported: Boolean,
    onOpenAppDetails: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenPortalWithScanner: () -> Unit
) {
    GlassCard(
        cornerRadius = 14.dp,
        borderColor = AmberWarning.copy(alpha = 0.40f),
        backgroundColor = GlassCardBg
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = if (overlaySupported) {
                    "لماذا يرجع زر «الظهور فوق التطبيقات» للإطفاء؟"
                } else {
                    "الظهور فوق التطبيقات غير مدعوم على هذا الجهاز"
                },
                style = MaterialTheme.typography.labelLarge,
                color = AmberWarning,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = if (overlaySupported) {
                    "1. اضغط «معلومات التطبيق» بالأسفل.\n" +
                        "2. اضغط الثلاث نقاط (⋮) ← «السماح بالإعدادات المقيدة».\n" +
                        "3. ارجع لصفحة «الظهور فوق التطبيقات» وفعّل المفتاح."
                } else {
                    "نظام هذا الجهاز يعطّل النوافذ العائمة تلقائياً؛ يمكنك استخدام «البوابة والمسح» كبديل مباشر."
                },
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onOpenAppDetails,
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .testTag("guide_open_app_details_button"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AmberWarning,
                        contentColor = MidnightBg
                    ),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("معلومات التطبيق", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = onOpenPortalWithScanner,
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .testTag("guide_open_portal_scanner_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("البوابة والمسح", fontSize = 12.sp)
                }
            }
            if (overlaySupported) {
                TextButton(
                    onClick = onOpenOverlaySettings,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(40.dp)
                        .testTag("guide_retry_overlay_button")
                ) {
                    Text("إعادة المحاولة في إعدادات الظهور", color = CyanSecondary)
                }
            }
        }
    }
}

@Composable
private fun HubAccessibilityGuideCard(
    onOpenSettings: () -> Unit,
    onOpenAppDetails: () -> Unit,
    onOpenPortalFallback: () -> Unit
) {
    GlassCard(
        cornerRadius = 14.dp,
        borderColor = CyanSecondary.copy(alpha = 0.40f)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "دليل تفعيل التعبئة التلقائية (Accessibility)",
                style = MaterialTheme.typography.labelLarge,
                color = CyanSecondary,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "1. اضغط «فتح الإعدادات» بالأسفل.\n" +
                    "2. اختر «التطبيقات المثبتة» ← «كرتي — التعبئة التلقائية».\n" +
                    "3. إذا ظهر محظور: افتح معلومات التطبيق ← (⋮) ← السماح بالإعدادات المقيدة.",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onOpenSettings,
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .testTag("guide_open_accessibility_button"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CyanSecondary,
                        contentColor = TextPrimary
                    ),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("فتح الإعدادات", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = onOpenAppDetails,
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .testTag("guide_accessibility_app_details_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("معلومات التطبيق", fontSize = 12.sp)
                }
            }
            OutlinedButton(
                onClick = onOpenPortalFallback,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(42.dp),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text("فتح بوابة الدخول", fontSize = 12.sp)
            }
        }
    }
}
